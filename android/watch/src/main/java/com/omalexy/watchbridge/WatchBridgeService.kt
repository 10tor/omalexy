package com.omalexy.watchbridge

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.ImageReader
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.speech.tts.TextToSpeech
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Base64
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

class WatchBridgeService : Service() {

    companion object {
        @Volatile
        var instance: WatchBridgeService? = null

        private const val CHANNEL_ID = "omalexy_watch_bridge"
        private const val NOTIF_ID = 2001
        private const val PREFS_NAME = "omalexy_watch_prefs"

        const val ACTION_CONNECT = "com.omalexy.watchbridge.CONNECT"
        const val ACTION_DISCOVER = "com.omalexy.watchbridge.DISCOVER"
        const val ACTION_DISCONNECT = "com.omalexy.watchbridge.DISCONNECT"
        const val ACTION_RECONNECT_BT = "com.omalexy.watchbridge.RECONNECT_BT"
        const val EXTRA_IP = "ip"
        const val EXTRA_PORT = "port"
        const val EXTRA_CODE = "code"
        const val EXTRA_FP = "fp"
    }

    private val controlTxQueue = LinkedBlockingQueue<JSONObject>(256)
    private val bulkTxQueue = LinkedBlockingQueue<JSONObject>(16)
    private val txSignal = Object()
    private val writeLock = Any()
    @Volatile private var txRunning = true
    private val txThread = Thread({
        while (txRunning) {
            val next = controlTxQueue.poll() ?: bulkTxQueue.poll()
            if (next != null) {
                sendPacketDirect(next)
                continue
            }
            synchronized(txSignal) {
                if (txRunning && controlTxQueue.isEmpty() && bulkTxQueue.isEmpty()) {
                    try { txSignal.wait(250L) } catch (_: InterruptedException) {}
                }
            }
        }
    }, "omalexy-watch-tx").apply { isDaemon = true }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val connectSeq = AtomicLong(0L)

    @Volatile private var socket: SSLSocket? = null
    @Volatile private var outStream: DataOutputStream? = null
    @Volatile private var userDisconnected = false
    @Volatile private var reconnectScheduled = false
    private var reconnectBackoffMs = 2000L

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var provisioning: ProvisioningManager? = null
    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false
    @Volatile private var pendingPasswordUnlock: String = ""

    @Volatile private var voiceRecording = false
    private var voiceThread: Thread? = null
    private val voiceSessionSeq = AtomicLong(0L)
    private val lastDiscoverMs = AtomicLong(0L)
    private val speechSeq = AtomicLong(0L)
    @Volatile private var activeAudioTrack: AudioTrack? = null

    @Volatile private var projResultCode = 0
    @Volatile private var projResultData: Intent? = null
    private var mediaProjection: MediaProjection? = null
    private var mediaProjectionCallback: MediaProjection.Callback? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var screenThread: HandlerThread? = null
    private var screenHandler: Handler? = null
    @Volatile private var screenBitmapsCleanup: (() -> Unit)? = null
    @Volatile private var lastFrameSentMs = 0L
    @Volatile private var streamFps = 10
    @Volatile private var streamQuality = 55
    @Volatile private var pendingStreamStart = false

    private var cachedBtKeyboard = ""
    private var cachedBtMouse = ""
    private val mouseLock = Any()
    private var pendingMouseDx = 0.0
    private var pendingMouseDy = 0.0
    private var mouseFlushPending = false

    @Volatile private var lastBatteryPct: Int = -1
    @Volatile private var lastBatteryCharging: Boolean? = null
    @Volatile private var lastTelemetryPushMs: Long = 0L

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!WatchState.connected) return
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            val pct = if (level >= 0 && scale > 0) (level * 100) / scale else {
                val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
                bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            }
            val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)
            val charging = if (plugged >= 0) plugged != 0 else {
                val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
                bm.isCharging
            }
            val now = android.os.SystemClock.elapsedRealtime()
            val changed = pct != lastBatteryPct || charging != lastBatteryCharging
            if (changed || now - lastTelemetryPushMs >= 30_000L) {
                sendPacket(buildTelemetry())
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        createNotificationChannel()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIF_ID,
                    buildNotification("Starting Watch Bridge..."),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(NOTIF_ID, buildNotification("Starting Watch Bridge..."))
            }
        } catch (e: Exception) {
            WatchState.statusText = "Foreground error: ${e.message}"
        }

        txThread.start()
        ContextCompat.registerReceiver(
            this,
            batteryReceiver,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        registerWifiCallback()
        refreshBtDevices()
        initTts()
        initProvisioning()
        mainHandler.postDelayed({ reconnectHidDevices() }, 1200L)
        mainHandler.postDelayed({ autoReconnectOrDiscover() }, 400L)
    }

    override fun onDestroy() {
        instance = null
        voiceRecording = false
        provisioning?.stop()
        provisioning = null
        try { tts?.shutdown() } catch (_: Exception) {}
        tts = null
        stopScreenCapture()
        try { unregisterReceiver(batteryReceiver) } catch (_: Exception) {}
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            networkCallback?.let { cm.unregisterNetworkCallback(it) }
        } catch (_: Exception) {}
        releaseLocks()
        closeSocket()
        txRunning = false
        synchronized(txSignal) { txSignal.notifyAll() }
        txThread.interrupt()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CONNECT -> {
                userDisconnected = false
                val ip = intent.getStringExtra(EXTRA_IP).orEmpty()
                val port = intent.getIntExtra(EXTRA_PORT, 45921)
                val code = intent.getStringExtra(EXTRA_CODE).orEmpty()
                val fp = intent.getStringExtra(EXTRA_FP).orEmpty()
                if (ip.isNotEmpty()) {
                    connectToLaptop(ip, port, code, fp)
                }
            }
            ACTION_DISCOVER -> discoverLaptops()
            ACTION_DISCONNECT -> {
                userDisconnected = true
                connectSeq.incrementAndGet()
                cancelVoiceRecording()
                pendingPasswordUnlock = ""
                pendingStreamStart = false
                stopScreenCapture()
                closeSocket()
                releaseLocks()
                WatchState.connected = false
                WatchState.unlocked = false
                WatchState.statusText = "Disconnected"
                WatchState.notifyChanged()
                updateNotification("Disconnected")
            }
            ACTION_RECONNECT_BT -> reconnectHidDevices()
            else -> {
                if (!WatchState.connected && !userDisconnected) {
                    autoReconnectOrDiscover()
                }
            }
        }
        return START_STICKY
    }

    private val wakeRenewRunnable = object : Runnable {
        override fun run() {
            if (socket != null && !userDisconnected) {
                renewWakeLock()
                mainHandler.postDelayed(this, 10 * 60 * 1000L)
            }
        }
    }

    private fun cancelVoiceRecording() {
        voiceSessionSeq.incrementAndGet()
        val wasRecording = voiceRecording || WatchState.recordingVoice
        voiceRecording = false
        WatchState.recordingVoice = false
        if (wasRecording) WatchState.notifyChanged()
    }

    private fun renewWakeLock() {
        try {
            wakeLock?.acquire(15 * 60 * 1000L)
        } catch (_: Exception) {}
    }

    private fun acquireLocks() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (wakeLock == null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "omalexy:watch_bridge_cpu").apply {
                    setReferenceCounted(false)
                }
            }
            // Bounded 15-minute wake lock, renewed every 10 minutes while connected.
            renewWakeLock()
        } catch (_: Exception) {}
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            if (wifiLock == null) {
                @Suppress("DEPRECATION")
                wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "omalexy:watch_bridge_wifi").apply {
                    setReferenceCounted(false)
                }
            }
            wifiLock?.let { if (!it.isHeld) it.acquire() }
        } catch (_: Exception) {}
        mainHandler.removeCallbacks(wakeRenewRunnable)
        mainHandler.postDelayed(wakeRenewRunnable, 10 * 60 * 1000L)
    }

    private fun releaseLocks() {
        mainHandler.removeCallbacks(wakeRenewRunnable)
        try { wakeLock?.let { if (it.isHeld) it.release() } } catch (_: Exception) {}
        try { wifiLock?.let { if (it.isHeld) it.release() } } catch (_: Exception) {}
    }

    private fun registerWifiCallback() {
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (!WatchState.connected && !userDisconnected) {
                        mainHandler.postDelayed({ autoReconnectOrDiscover() }, 350L)
                    }
                }
            }
            networkCallback = cb
            cm.registerNetworkCallback(req, cb)
        } catch (_: Exception) {}
    }

    private fun prefs() = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun deviceId(): String {
        val p = prefs()
        var id = p.getString("device_id", null)
        if (id.isNullOrBlank()) {
            id = "watch-" + UUID.randomUUID().toString()
            p.edit().putString("device_id", id).apply()
        }
        return id
    }

    private fun autoReconnectOrDiscover() {
        if (WatchState.connected || userDisconnected) return
        val p = prefs()
        val ip = p.getString("ip", "").orEmpty()
        val port = p.getInt("port", 45921)
        val fp = p.getString("fp", "").orEmpty()
        val token = p.getString("device_token", "").orEmpty()
        if (ip.isNotEmpty() && token.isNotEmpty()) {
            connectToLaptop(ip, port, "", fp)
        } else {
            discoverLaptops()
        }
    }

    private fun normalizeFp(fp: String): String =
        fp.filter { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }.lowercase()

    fun discoverLaptops() {
        val now = android.os.SystemClock.elapsedRealtime()
        val prev = lastDiscoverMs.get()
        if (now - prev < 2000L || !lastDiscoverMs.compareAndSet(prev, now)) return
        Thread {
            var sock: DatagramSocket? = null
            try {
                sock = DatagramSocket()
                sock.broadcast = true
                sock.soTimeout = 1400
                val probe = "OMALEXY_DISCOVER".toByteArray(Charsets.UTF_8)
                val targets = mutableSetOf<InetAddress>()
                try { targets.add(InetAddress.getByName("255.255.255.255")) } catch (_: Exception) {}
                try {
                    val ifaces = NetworkInterface.getNetworkInterfaces()
                    while (ifaces.hasMoreElements()) {
                        val iface = ifaces.nextElement()
                        if (!iface.isUp || iface.isLoopback) continue
                        for (ia in iface.interfaceAddresses) {
                            val addr = ia.address
                            val bcast = ia.broadcast
                            if (addr is Inet4Address && bcast != null) {
                                targets.add(bcast)
                            }
                        }
                    }
                } catch (_: Exception) {}
                for (t in targets) {
                    try { sock.send(DatagramPacket(probe, probe.size, t, 45920)) } catch (_: Exception) {}
                }
                val buf = ByteArray(2048)
                val pkt = DatagramPacket(buf, buf.size)
                val deadline = System.currentTimeMillis() + 1800L
                while (System.currentTimeMillis() < deadline) {
                    try {
                        sock.receive(pkt)
                        val obj = JSONObject(String(pkt.data, 0, pkt.length, Charsets.UTF_8))
                        if (obj.optString("type") == "omalexy.beacon" || obj.optString("service") == "omalexy") {
                            val discoveredPort = obj.optInt("tlsPort", 45921)
                            if (discoveredPort !in 1..65535) continue
                            val discoveredFp = normalizeFp(obj.optString("fingerprint", ""))
                            if (discoveredFp.isNotEmpty() && discoveredFp.length != 64) continue
                            WatchState.discoveredHost = obj.optString("host", "Omarchy")
                            WatchState.discoveredIp = obj.optString("ip", pkt.address.hostAddress ?: "")
                            WatchState.discoveredPort = discoveredPort
                            WatchState.discoveredFp = discoveredFp
                            WatchState.statusText = "Found ${WatchState.discoveredHost} (${WatchState.discoveredIp})"
                            WatchState.notifyChanged()
                            break
                        }
                    } catch (_: Exception) {
                        break
                    }
                }
            } catch (_: Exception) {
            } finally {
                try { sock?.close() } catch (_: Exception) {}
            }
        }.start()
    }

    fun connectToLaptop(ip: String, port: Int, pairingCode: String, expectedFp: String) {
        if (ip.isBlank() || port !in 1..65535) {
            WatchState.statusText = "Invalid laptop address"
            WatchState.notifyChanged()
            return
        }
        val normExpected = normalizeFp(expectedFp)
        val seq = connectSeq.incrementAndGet()
        WatchState.statusText = "Connecting to $ip:$port..."
        WatchState.notifyChanged()

        Thread {
            var ssl: SSLSocket? = null
            var serverFp = normExpected
            try {
                closeSocket()
                val tm = object : X509TrustManager {
                    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                        val cert = chain?.firstOrNull() ?: throw CertificateException("No server cert")
                        val digest = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
                        val hex = digest.joinToString("") { "%02x".format(it) }
                        if (normExpected.isNotEmpty()) {
                            if (!MessageDigest.isEqual(hex.toByteArray(Charsets.UTF_8), normExpected.toByteArray(Charsets.UTF_8))) {
                                throw CertificateException("Fingerprint mismatch")
                            }
                        } else if (pairingCode.isBlank()) {
                            throw CertificateException("Missing pinned certificate fingerprint")
                        }
                        serverFp = hex
                    }
                    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                }
                val sslCtx = SSLContext.getInstance("TLS")
                sslCtx.init(null, arrayOf<TrustManager>(tm), null)
                val s = sslCtx.socketFactory.createSocket() as SSLSocket
                ssl = s
                val allowedProtos = s.supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }.toTypedArray()
                if (allowedProtos.isNotEmpty()) s.enabledProtocols = allowedProtos
                s.connect(InetSocketAddress(ip, port), 5000)
                s.tcpNoDelay = true
                s.soTimeout = 0
                s.startHandshake()

                if (seq != connectSeq.get()) {
                    try { s.close() } catch (_: Exception) {}
                    return@Thread
                }

                val published = synchronized(writeLock) {
                    if (seq != connectSeq.get()) {
                        false
                    } else {
                        socket = s
                        outStream = DataOutputStream(BufferedOutputStream(s.outputStream, 16 * 1024))
                        true
                    }
                }
                if (!published) {
                    try { s.close() } catch (_: Exception) {}
                    return@Thread
                }
                acquireLocks()
                if (seq != connectSeq.get()) {
                    discardSocket(s)
                    releaseLocks()
                    return@Thread
                }
                val input = DataInputStream(BufferedInputStream(s.inputStream, 32 * 1024))

                val p = prefs()
                val savedFp = normalizeFp(p.getString("fp", "").orEmpty())
                val fpMatchesSaved = savedFp.isNotEmpty() &&
                    MessageDigest.isEqual(serverFp.toByteArray(Charsets.UTF_8), savedFp.toByteArray(Charsets.UTF_8))
                val savedDeviceToken = if (fpMatchesSaved) p.getString("device_token", "").orEmpty() else ""
                val savedAuthToken = if (fpMatchesSaved) p.getString("auth_token", "").orEmpty() else ""
                val pairReq = JSONObject()
                    .put("type", "pair.request")
                    .put("role", "watch")
                    .put("deviceId", deviceId())
                    .put("deviceName", "${Build.MODEL} Watch")
                    .put("model", "${Build.MANUFACTURER} ${Build.MODEL}")
                if (pairingCode.isNotEmpty()) pairReq.put("code", pairingCode)
                if (savedDeviceToken.isNotEmpty()) pairReq.put("deviceToken", savedDeviceToken)
                if (savedAuthToken.isNotEmpty()) pairReq.put("authToken", savedAuthToken)
                sendPacketDirect(pairReq)

                while (seq == connectSeq.get() && !s.isClosed) {
                    val len = input.readInt()
                    if (len <= 0 || len > 16 * 1024 * 1024) break
                    val payload = ByteArray(len)
                    input.readFully(payload)
                    try {
                        val obj = JSONObject(String(payload, Charsets.UTF_8))
                        handlePacket(ip, port, serverFp, obj)
                    } catch (_: Exception) {
                    }
                }
            } catch (e: Exception) {
                if (seq == connectSeq.get()) {
                    WatchState.statusText = "Link offline: ${e.message}"
                }
            } finally {
                val activeSsl = ssl
                if (activeSsl != null) {
                    discardSocket(activeSsl)
                }
                if (seq == connectSeq.get()) {
                    pendingPasswordUnlock = ""
                    cancelVoiceRecording()
                    releaseLocks()
                    WatchState.connected = false
                    WatchState.unlocked = false
                    stopScreenCapture()
                    if (!userDisconnected) {
                        if (!WatchState.statusText.startsWith("Link offline")) {
                            WatchState.statusText = "Link offline"
                        }
                        updateNotification("Reconnecting...")
                        scheduleReconnect()
                    }
                    WatchState.notifyChanged()
                }
            }
        }.start()
    }

    private fun scheduleReconnect() {
        if (userDisconnected || reconnectScheduled) return
        reconnectScheduled = true
        val delay = reconnectBackoffMs
        reconnectBackoffMs = (reconnectBackoffMs * 2).coerceAtMost(15000L)
        mainHandler.postDelayed({
            reconnectScheduled = false
            autoReconnectOrDiscover()
        }, delay)
    }

    private fun discardSocket(expected: SSLSocket) {
        val toClose: SSLSocket?
        synchronized(writeLock) {
            if (socket === expected) {
                toClose = socket
                socket = null
                outStream = null
                controlTxQueue.clear()
                bulkTxQueue.clear()
            } else {
                toClose = expected
            }
        }
        try { toClose?.close() } catch (_: Exception) {}
    }

    private fun closeSocket() {
        val old: SSLSocket?
        synchronized(writeLock) {
            old = socket
            socket = null
            outStream = null
            controlTxQueue.clear()
            bulkTxQueue.clear()
        }
        try { old?.close() } catch (_: Exception) {}
    }

    fun sendPacket(obj: JSONObject) {
        controlTxQueue.offer(obj)
        synchronized(txSignal) { txSignal.notify() }
    }

    private fun sendBulkPacket(obj: JSONObject) {
        bulkTxQueue.offer(obj)
        synchronized(txSignal) { txSignal.notify() }
    }

    private fun sendPacketDirect(obj: JSONObject) {
        try {
            val bytes = obj.toString().toByteArray(Charsets.UTF_8)
            synchronized(writeLock) {
                val out = outStream ?: return
                out.writeInt(bytes.size)
                out.write(bytes)
                out.flush()
            }
        } catch (_: Exception) {
        }
    }

    fun sendRawKey(evdev: Int, pressed: Boolean, label: String) {
        WatchState.lastKey = "$label (${if (pressed) "down" else "up"})"
        sendPacket(
            JSONObject()
                .put("type", "input.raw_key")
                .put("evdev", evdev)
                .put("pressed", pressed)
        )
    }

    fun queueMouseMove(dx: Double, dy: Double) {
        var schedule = false
        synchronized(mouseLock) {
            pendingMouseDx += dx
            pendingMouseDy += dy
            if (!mouseFlushPending) {
                mouseFlushPending = true
                schedule = true
            }
        }
        if (schedule) {
            mainHandler.post {
                val sendDx: Double
                val sendDy: Double
                synchronized(mouseLock) {
                    sendDx = pendingMouseDx
                    sendDy = pendingMouseDy
                    pendingMouseDx = 0.0
                    pendingMouseDy = 0.0
                    mouseFlushPending = false
                }
                if (kotlin.math.abs(sendDx) > 0.05 || kotlin.math.abs(sendDy) > 0.05) {
                    sendPacket(
                        JSONObject()
                            .put("type", "input.mouse_move")
                            .put("dx", sendDx)
                            .put("dy", sendDy)
                    )
                }
            }
        }
    }

    fun setBridgeEnabled(enabled: Boolean, notifyServer: Boolean) {
        WatchState.bridgeEnabled = enabled
        WatchState.notifyChanged()
        chimeFeedback(if (enabled) 1 else 2)
        if (notifyServer && WatchState.connected) {
            sendPacket(buildTelemetry())
        }
    }

    fun setProjectionResult(resultCode: Int, data: Intent?) {
        projResultCode = resultCode
        projResultData = data
        WatchState.projectionReady = (resultCode == Activity.RESULT_OK && data != null)
        WatchState.notifyChanged()
        if (pendingStreamStart && WatchState.projectionReady) {
            pendingStreamStart = false
            startScreenCapture(streamFps, streamQuality)
        }
    }

    private fun handlePacket(ip: String, port: Int, fp: String, obj: JSONObject) {
        when (obj.optString("type")) {
            "pair.result" -> {
                if (obj.optBoolean("ok")) {
                    val token = obj.optString("deviceToken")
                    val host = obj.optString("host", "Omarchy")
                    val restored = obj.optBoolean("unlocked", false)
                    val authTok = obj.optString("authToken", "")
                    val ed = prefs().edit()
                        .putString("ip", ip)
                        .putInt("port", port)
                    if (fp.isNotBlank()) ed.putString("fp", fp)
                    if (token.isNotBlank()) ed.putString("device_token", token)
                    if (restored && authTok.isNotEmpty()) {
                        ed.putString("auth_token", authTok)
                    } else {
                        ed.remove("auth_token")
                    }
                    ed.apply()
                    reconnectBackoffMs = 2000L
                    WatchState.connected = true
                    WatchState.unlocked = restored
                    WatchState.hostName = host
                    WatchState.hostIp = ip
                    WatchState.watchIp = provisioning?.localIpAddress().orEmpty()
                    WatchState.statusText = if (restored) "Bridge live ($host)" else "Paired ($host) — authorize input on laptop"
                    WatchState.notifyChanged()
                    updateNotification(WatchState.statusText)
                    chimeFeedback(1)
                    refreshBtDevices()
                    sendPacket(buildTelemetry())
                    val pw = pendingPasswordUnlock
                    pendingPasswordUnlock = ""
                    if (!restored && pw.isNotEmpty()) {
                        sendPacket(JSONObject().put("type", "auth.login").put("password", pw))
                    }
                } else {
                    pendingPasswordUnlock = ""
                    prefs().edit().remove("device_token").remove("auth_token").apply()
                    WatchState.connected = false
                    WatchState.unlocked = false
                    WatchState.statusText = obj.optString("error", "Pair rejected")
                    WatchState.notifyChanged()
                    stopScreenCapture()
                    closeSocket()
                    releaseLocks()
                }
            }
            "auth.result" -> {
                if (obj.optBoolean("ok")) {
                    val authTok = obj.optString("authToken", "")
                    if (authTok.isNotEmpty()) {
                        prefs().edit().putString("auth_token", authTok).apply()
                    }
                    WatchState.unlocked = true
                    WatchState.statusText = "Bridge live (${WatchState.hostName})"
                    WatchState.notifyChanged()
                    updateNotification(WatchState.statusText)
                    chimeFeedback(1)
                } else {
                    pendingPasswordUnlock = ""
                    pendingStreamStart = false
                    WatchState.unlocked = false
                    prefs().edit().remove("auth_token").apply()
                    stopScreenCapture()
                    WatchState.statusText = obj.optString("error", "Auth rejected")
                    WatchState.notifyChanged()
                }
            }
            "auth.required" -> {
                pendingPasswordUnlock = ""
                pendingStreamStart = false
                WatchState.unlocked = false
                prefs().edit().remove("auth_token").apply()
                stopScreenCapture()
                WatchState.statusText = "Input locked — authorize on laptop"
                WatchState.notifyChanged()
            }
            "watch.screen_stream" -> {
                if (!WatchState.connected || !WatchState.unlocked) return
                val active = obj.optBoolean("active", false)
                val fps = obj.optInt("fps", 10).coerceIn(1, 20)
                val quality = obj.optInt("quality", 55).coerceIn(25, 85)
                if (active) {
                    startScreenCapture(fps, quality)
                } else {
                    pendingStreamStart = false
                    stopScreenCapture()
                }
            }
            "watch.tap" -> {
                if (!WatchState.connected || !WatchState.unlocked) return
                WatchAccessibilityService.instance?.performTap(
                    obj.optDouble("normX", 0.5),
                    obj.optDouble("normY", 0.5)
                )
            }
            "watch.swipe" -> {
                if (!WatchState.connected || !WatchState.unlocked) return
                WatchAccessibilityService.instance?.performSwipe(
                    obj.optDouble("startX", 0.5),
                    obj.optDouble("startY", 0.8),
                    obj.optDouble("endX", 0.5),
                    obj.optDouble("endY", 0.2),
                    obj.optInt("durationMs", 220)
                )
            }
            "watch.action" -> {
                if (!WatchState.connected || !WatchState.unlocked) return
                WatchAccessibilityService.instance?.performNavAction(obj.optString("action"))
            }
            "watch.text" -> {
                if (!WatchState.connected || !WatchState.unlocked) return
                WatchAccessibilityService.instance?.injectText(obj.optString("text"))
            }
            "watch.bridge_set" -> {
                if (!WatchState.connected || !WatchState.unlocked) return
                setBridgeEnabled(obj.optBoolean("enabled", true), notifyServer = true)
            }
            "watch.ring" -> {
                if (!WatchState.connected) return
                chimeFeedback(3)
            }
            "watch.speak" -> {
                if (!WatchState.connected) return
                val txt = obj.optString("text").trim()
                if (txt.isNotEmpty() && !voiceRecording) {
                    speakText(txt)
                }
            }
            "watch.speak_audio" -> {
                if (!WatchState.connected) return
                val b64 = obj.optString("wavBase64")
                val txt = obj.optString("text").trim()
                if (txt.isNotEmpty()) {
                    WatchState.statusText = txt
                    WatchState.notifyChanged()
                }
                if (b64.isNotEmpty() && !voiceRecording) {
                    val wav = try { Base64.decode(b64, Base64.DEFAULT) } catch (_: Exception) { null }
                    if (wav != null) playWavBytes(wav)
                }
            }
            "watch.voice_record" -> {
                if (!WatchState.connected) return
                val active = obj.optBoolean("active", true)
                val enrollOnly = obj.optBoolean("enrollOnly", false)
                if (active) {
                    if (!voiceRecording) startVoiceRecord(enrollOnly)
                } else {
                    cancelVoiceRecording()
                }
            }
        }
    }

    private fun startScreenCapture(fps: Int, quality: Int) {
        streamFps = fps
        streamQuality = quality
        if (projResultCode != Activity.RESULT_OK || projResultData == null) {
            pendingStreamStart = true
            WatchState.statusText = "Requesting screen capture permission..."
            WatchState.notifyChanged()
            try {
                val i = Intent(this, WatchBridgeActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    putExtra(WatchBridgeActivity.EXTRA_REQUEST_PROJECTION, true)
                }
                startActivity(i)
            } catch (e: Exception) {
                sendPacket(
                    JSONObject()
                        .put("type", "watch.screen_status")
                        .put("active", false)
                        .put("error", "Screen capture permission required: ${e.message}")
                )
            }
            return
        }

        stopScreenCapture(notifyStopped = false)
        lastFrameSentMs = 0L
        try {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val proj = mpm.getMediaProjection(projResultCode, projResultData!!) ?: run {
                sendPacket(JSONObject().put("type", "watch.screen_status").put("active", false).put("error", "Projection unavailable"))
                return
            }
            mediaProjection = proj

            val dm = resources.displayMetrics
            val maxSide = 640
            val scale = minOf(1f, maxSide.toFloat() / maxOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1))
            val w = (dm.widthPixels * scale).toInt().coerceAtLeast(160)
            val h = (dm.heightPixels * scale).toInt().coerceAtLeast(160)

            val thread = HandlerThread("omalexy_watch_screen").apply { start() }
            screenThread = thread
            val handler = Handler(thread.looper)
            screenHandler = handler

            val cb = object : MediaProjection.Callback() {
                override fun onStop() {
                    stopScreenCapture()
                }
            }
            mediaProjectionCallback = cb
            proj.registerCallback(cb, handler)

            var localBmp: Bitmap? = null
            var localCrop: Bitmap? = null
            screenBitmapsCleanup = {
                try { localBmp?.recycle() } catch (_: Exception) {}
                localBmp = null
                try { localCrop?.recycle() } catch (_: Exception) {}
                localCrop = null
            }
            val jpegOut = ByteArrayOutputStream(32 * 1024)

            val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
            imageReader = reader
            reader.setOnImageAvailableListener({ ir ->
                val img = try { ir.acquireLatestImage() } catch (_: Exception) { null } ?: return@setOnImageAvailableListener
                try {
                    if (!WatchState.connected || !WatchState.unlocked) return@setOnImageAvailableListener
                    // Backpressure: drop frame if a previous bulk frame/upload is still queued.
                    if (bulkTxQueue.size > 1) return@setOnImageAvailableListener
                    val now = System.currentTimeMillis()
                    val minInterval = (1000L / streamFps.coerceAtLeast(1))
                    if (now - lastFrameSentMs < minInterval) return@setOnImageAvailableListener
                    lastFrameSentMs = now

                    val plane = img.planes[0]
                    val buffer = plane.buffer
                    val pixelStride = plane.pixelStride
                    val rowStride = plane.rowStride
                    val rowPadding = rowStride - pixelStride * w
                    val bmpW = w + rowPadding / pixelStride
                    var bmp = localBmp
                    if (bmp == null || bmp.isRecycled || bmp.width != bmpW || bmp.height != h) {
                        bmp?.recycle()
                        bmp = Bitmap.createBitmap(bmpW, h, Bitmap.Config.ARGB_8888)
                        localBmp = bmp
                    }
                    bmp.copyPixelsFromBuffer(buffer)
                    val target = if (rowPadding > 0) {
                        var crop = localCrop
                        if (crop == null || crop.isRecycled || crop.width != w || crop.height != h) {
                            crop?.recycle()
                            crop = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                            localCrop = crop
                        }
                        val c = android.graphics.Canvas(crop)
                        c.drawBitmap(bmp, 0f, 0f, null)
                        crop
                    } else bmp

                    jpegOut.reset()
                    target.compress(Bitmap.CompressFormat.JPEG, streamQuality, jpegOut)

                    val b64 = Base64.encodeToString(jpegOut.toByteArray(), Base64.NO_WRAP)
                    sendBulkPacket(
                        JSONObject()
                            .put("type", "watch.screen_frame")
                            .put("jpegBase64", b64)
                            .put("width", w)
                            .put("height", h)
                    )
                } catch (_: Exception) {
                } finally {
                    img.close()
                }
            }, handler)

            virtualDisplay = proj.createVirtualDisplay(
                "OmalexyWatchScreen",
                w, h, dm.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface, null, handler
            )
            WatchState.screenStreaming = true
            WatchState.notifyChanged()
            sendPacket(JSONObject().put("type", "watch.screen_status").put("active", true))
        } catch (e: Exception) {
            stopScreenCapture()
            sendPacket(
                JSONObject()
                    .put("type", "watch.screen_status")
                    .put("active", false)
                    .put("error", e.message ?: "Capture failed")
            )
        }
    }

    private fun stopScreenCapture(notifyStopped: Boolean = true) {
        WatchState.screenStreaming = false
        lastFrameSentMs = 0L
        try { imageReader?.setOnImageAvailableListener(null, null) } catch (_: Exception) {}
        try { virtualDisplay?.release() } catch (_: Exception) {}
        virtualDisplay = null
        try { imageReader?.close() } catch (_: Exception) {}
        imageReader = null
        try {
            val cb = mediaProjectionCallback
            if (cb != null) mediaProjection?.unregisterCallback(cb)
        } catch (_: Exception) {}
        mediaProjectionCallback = null
        try { mediaProjection?.stop() } catch (_: Exception) {}
        mediaProjection = null
        val cleanup = screenBitmapsCleanup
        screenBitmapsCleanup = null
        val h = screenHandler
        screenHandler = null
        val t = screenThread
        screenThread = null
        if (cleanup != null) {
            if (h != null && t != null && t.isAlive) {
                h.post { cleanup() }
            } else {
                cleanup()
            }
        }
        try { t?.quitSafely() } catch (_: Exception) {}
        WatchState.notifyChanged()
        if (notifyStopped && WatchState.connected) {
            sendPacket(JSONObject().put("type", "watch.screen_status").put("active", false))
        }
    }

    @SuppressLint("MissingPermission")
    fun reconnectHidDevices() {
        try {
            val bm = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
            val adapter: BluetoothAdapter = bm.adapter ?: return
            adapter.getProfileProxy(this, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                    try {
                        val connectMethod = proxy.javaClass.getMethod("connect", BluetoothDevice::class.java)
                        for (dev in adapter.bondedDevices) {
                            val name = dev.name.orEmpty()
                            val isHid = name.contains("Zebronics", true) ||
                                name.contains("Toad", true) ||
                                name.contains("Mouse", true) ||
                                name.contains("Keyboard", true)
                            if (isHid && proxy.getConnectionState(dev) != BluetoothProfile.STATE_CONNECTED) {
                                connectMethod.invoke(proxy, dev)
                            }
                        }
                    } catch (_: Exception) {
                    } finally {
                        adapter.closeProfileProxy(profile, proxy)
                        mainHandler.postDelayed({ refreshBtDevices() }, 1500L)
                    }
                }
                override fun onServiceDisconnected(profile: Int) {}
            }, 4)
        } catch (_: Exception) {
        }
    }

    @SuppressLint("MissingPermission")
    private fun refreshBtDevices() {
        try {
            val bm = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
            val adapter: BluetoothAdapter = bm.adapter ?: return
            // HID Host profile = 4 on Android
            adapter.getProfileProxy(this, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                    val devs = proxy.connectedDevices
                    val kbd = devs.firstOrNull { d ->
                        d.name.orEmpty().contains("Zebronics", ignoreCase = true) ||
                            d.name.orEmpty().contains("Keyboard", ignoreCase = true)
                    }
                    val mse = devs.firstOrNull { d ->
                        d.name.orEmpty().contains("Mouse", ignoreCase = true) ||
                            d.name.orEmpty().contains("Toad", ignoreCase = true)
                    }
                    cachedBtKeyboard = kbd?.name.orEmpty()
                    cachedBtMouse = mse?.name.orEmpty()
                    adapter.closeProfileProxy(profile, proxy)
                    if (WatchState.connected) sendPacket(buildTelemetry())
                }
                override fun onServiceDisconnected(profile: Int) {}
            }, 4)
        } catch (_: Exception) {
        }
    }

    @Suppress("DEPRECATION")
    private fun buildTelemetry(): JSONObject {
        val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val charging = bm.isCharging
        lastBatteryPct = pct
        lastBatteryCharging = charging
        lastTelemetryPushMs = android.os.SystemClock.elapsedRealtime()
        var ssid = ""
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            ssid = wm.connectionInfo?.ssid?.trim('"').orEmpty()
            if (ssid == "<unknown ssid>") ssid = ""
        } catch (_: Exception) {}
        return JSONObject()
            .put("type", "watch.telemetry")
            .put("battery", pct)
            .put("charging", charging)
            .put("wifi", ssid)
            .put("bridgeEnabled", WatchState.bridgeEnabled)
            .put("btKeyboard", cachedBtKeyboard)
            .put("btMouse", cachedBtMouse)
            .put("lastKey", WatchState.lastKey)
    }

    private fun chimeFeedback(count: Int) {
        try {
            val vib = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            if (vib != null && vib.hasVibrator()) {
                val pattern = LongArray(count * 2) { idx -> if (idx % 2 == 0) 0L else 65L }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vib.vibrate(VibrationEffect.createWaveform(pattern, -1))
                } else {
                    @Suppress("DEPRECATION")
                    vib.vibrate(pattern, -1)
                }
            }
        } catch (_: Exception) {}
        try {
            val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 45)
            tg.startTone(ToneGenerator.TONE_PROP_BEEP, 80)
            mainHandler.postDelayed({ try { tg.release() } catch (_: Exception) {} }, 250L)
        } catch (_: Exception) {}
    }

    private fun initTts() {
        try {
            tts = TextToSpeech(this) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    tts?.language = Locale.US
                    tts?.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    ttsReady = true
                }
            }
        } catch (_: Exception) {}
    }

    fun speakText(text: String) {
        WatchState.statusText = text
        WatchState.notifyChanged()
        if (!ttsReady) {
            chimeFeedback(2)
            return
        }
        try {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "omalexy_watch_tts")
        } catch (_: Exception) {
            chimeFeedback(2)
        }
    }

    private fun stopSpeaking() {
        speechSeq.incrementAndGet()
        try { tts?.stop() } catch (_: Exception) {}
        val tr = activeAudioTrack
        activeAudioTrack = null
        if (tr != null) {
            try { tr.pause() } catch (_: Exception) {}
            try { tr.flush() } catch (_: Exception) {}
            try { tr.stop() } catch (_: Exception) {}
        }
    }

    private fun playWavBytes(wav: ByteArray) {
        if (wav.size <= 44) return
        stopSpeaking()
        val mySeq = speechSeq.get()
        Thread {
            var track: AudioTrack? = null
            try {
                // Parse WAV header for sampleRate, channels, data offset
                var sampleRate = 22050
                var channels = 1
                var dataOffset = 44
                var dataSize = wav.size - 44
                var pos = 12
                while (pos + 8 <= wav.size) {
                    val id = String(wav, pos, 4, Charsets.US_ASCII)
                    val sz = (wav[pos + 4].toLong() and 0xffL) or
                        ((wav[pos + 5].toLong() and 0xffL) shl 8) or
                        ((wav[pos + 6].toLong() and 0xffL) shl 16) or
                        ((wav[pos + 7].toLong() and 0xffL) shl 24)
                    pos += 8
                    if (sz < 0L || pos.toLong() + sz > wav.size.toLong()) break
                    if (id == "fmt " && sz >= 16L && pos + 16 <= wav.size) {
                        channels = (wav[pos + 2].toInt() and 0xff) or ((wav[pos + 3].toInt() and 0xff) shl 8)
                        sampleRate = (wav[pos + 4].toInt() and 0xff) or
                            ((wav[pos + 5].toInt() and 0xff) shl 8) or
                            ((wav[pos + 6].toInt() and 0xff) shl 16) or
                            ((wav[pos + 7].toInt() and 0xff) shl 24)
                    } else if (id == "data") {
                        dataOffset = pos
                        dataSize = sz.toInt().coerceAtMost(wav.size - pos)
                        break
                    }
                    val step = sz + (sz and 1L)
                    if (pos.toLong() + step > wav.size.toLong()) break
                    pos += step.toInt()
                }
                if (sampleRate !in 8000..96000 || channels !in 1..2 || dataSize <= 0) return@Thread
                val chMask = if (channels >= 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
                val minBuf = AudioTrack.getMinBufferSize(
                    sampleRate, chMask, AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(4096)
                track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(chMask)
                            .build()
                    )
                    .setBufferSizeInBytes(minBuf)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                if (speechSeq.get() != mySeq || voiceRecording) return@Thread
                activeAudioTrack = track
                track.play()
                track.write(wav, dataOffset, dataSize)
                try { track.stop() } catch (_: Exception) {}
            } catch (_: Exception) {
                chimeFeedback(2)
            } finally {
                if (activeAudioTrack === track) activeAudioTrack = null
                try { track?.release() } catch (_: Exception) {}
            }
        }.start()
    }

    private fun initProvisioning() {
        provisioning = ProvisioningManager(
            context = this,
            onProvisionRequest = { ssid, _, ip, code, pw ->
                userDisconnected = false
                if (pw.isNotEmpty()) pendingPasswordUnlock = pw
                val delayMs = if (ssid.isNotEmpty()) 4500L else 100L
                mainHandler.postDelayed({
                    val targetIp = ip.ifEmpty { WatchState.discoveredIp }.ifEmpty { prefs().getString("ip", "").orEmpty() }
                    if (targetIp.isNotEmpty()) {
                        val savedFp = prefs().getString("fp", "").orEmpty()
                        val savedIp = prefs().getString("ip", "").orEmpty()
                        val fp = when {
                            targetIp == WatchState.discoveredIp && WatchState.discoveredFp.isNotEmpty() -> WatchState.discoveredFp
                            targetIp == savedIp -> savedFp
                            else -> ""
                        }
                        if (fp.isEmpty() && code.isEmpty()) {
                            discoverLaptops()
                            return@postDelayed
                        }
                        connectToLaptop(targetIp, 45921, code, fp)
                    } else {
                        discoverLaptops()
                    }
                }, delayMs)
            },
            onDiscoverRequest = { discoverLaptops() },
            isAlreadyPaired = { WatchState.connected || !prefs().getString("device_token", "").isNullOrEmpty() }
        ).also { mgr ->
            mgr.start()
            WatchState.watchIp = mgr.localIpAddress()
        }
    }

    fun toggleVoiceRecord(enrollOnly: Boolean = false) {
        if (voiceRecording) {
            cancelVoiceRecording()
            return
        }
        startVoiceRecord(enrollOnly)
    }

    @SuppressLint("MissingPermission")
    fun startVoiceRecord(enrollOnly: Boolean = false) {
        if (voiceRecording) return
        if (!WatchState.connected) {
            speakText("Connect to laptop first")
            return
        }
        stopSpeaking()
        val myVoiceSeq = voiceSessionSeq.incrementAndGet()
        voiceRecording = true
        WatchState.recordingVoice = true
        WatchState.statusText = if (enrollOnly) "Listening (enroll voice)..." else "Listening for AI request..."
        WatchState.notifyChanged()
        chimeFeedback(1)

        voiceThread = Thread {
            try { Thread.sleep(110L) } catch (_: Exception) {}
            val sampleRate = 16000
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(3200)
            var recorder: AudioRecord? = null
            // Reserve 44-byte WAV header up front so we patch sizes in place without copying PCM.
            val wavOut = ByteArrayOutputStream(64 * 1024).apply { write(ByteArray(44)) }
            try {
                recorder = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    throw IllegalStateException("Mic unavailable")
                }
                recorder.startRecording()
                val buf = ByteArray(1600) // 50 ms at 16 kHz 16-bit mono
                val startMs = System.currentTimeMillis()
                var speechStarted = false
                var lastLoudMs = startMs
                while (voiceRecording && voiceSessionSeq.get() == myVoiceSeq) {
                    val elapsed = System.currentTimeMillis() - startMs
                    if (elapsed > 15000L) break
                    val n = recorder.read(buf, 0, buf.size)
                    if (n > 0) {
                        wavOut.write(buf, 0, n)
                        var maxAmp = 0
                        var i = 0
                        while (i + 1 < n) {
                            val s = ((buf[i + 1].toInt() shl 8) or (buf[i].toInt() and 0xff))
                            val absS = kotlin.math.abs(s)
                            if (absS > maxAmp) maxAmp = absS
                            i += 2
                        }
                        val now = System.currentTimeMillis()
                        if (maxAmp > 520) {
                            speechStarted = true
                            lastLoudMs = now
                        } else if (speechStarted && elapsed > 1000L && (now - lastLoudMs) > 850L) {
                            break
                        }
                    }
                }
                if (voiceSessionSeq.get() != myVoiceSeq) return@Thread
                val wavBytes = wavOut.toByteArray()
                val pcmSize = (wavBytes.size - 44).coerceAtLeast(0)
                val minBytes = (sampleRate * 2 * 65) / 100
                if (speechStarted && pcmSize >= minBytes && WatchState.connected) {
                    writeWavHeaderInPlace(wavBytes, pcmSize, sampleRate)
                    val b64 = Base64.encodeToString(wavBytes, Base64.NO_WRAP)
                    sendBulkPacket(
                        JSONObject()
                            .put("type", "watch.voice_prompt")
                            .put("wavBase64", b64)
                            .put("enrollOnly", enrollOnly)
                    )
                    WatchState.statusText = if (enrollOnly) "Sent voice sample" else "Sent voice to AI..."
                } else if (WatchState.connected) {
                    WatchState.statusText = "Cancelled short press"
                }
            } catch (e: Exception) {
                if (voiceSessionSeq.get() == myVoiceSeq) {
                    WatchState.statusText = "Mic error: ${e.message}"
                }
            } finally {
                if (voiceSessionSeq.get() == myVoiceSeq) {
                    voiceRecording = false
                    WatchState.recordingVoice = false
                    WatchState.notifyChanged()
                    chimeFeedback(1)
                }
                try { recorder?.stop() } catch (_: Exception) {}
                try { recorder?.release() } catch (_: Exception) {}
            }
        }.also { it.start() }
    }

    private fun writeWavHeaderInPlace(out: ByteArray, pcmSize: Int, sampleRate: Int) {
        val totalDataLen = pcmSize + 36
        val byteRate = sampleRate * 2
        out[0] = 'R'.code.toByte(); out[1] = 'I'.code.toByte(); out[2] = 'F'.code.toByte(); out[3] = 'F'.code.toByte()
        out[4] = (totalDataLen and 0xff).toByte(); out[5] = ((totalDataLen shr 8) and 0xff).toByte()
        out[6] = ((totalDataLen shr 16) and 0xff).toByte(); out[7] = ((totalDataLen shr 24) and 0xff).toByte()
        out[8] = 'W'.code.toByte(); out[9] = 'A'.code.toByte(); out[10] = 'V'.code.toByte(); out[11] = 'E'.code.toByte()
        out[12] = 'f'.code.toByte(); out[13] = 'm'.code.toByte(); out[14] = 't'.code.toByte(); out[15] = ' '.code.toByte()
        out[16] = 16; out[20] = 1; out[22] = 1
        out[24] = (sampleRate and 0xff).toByte(); out[25] = ((sampleRate shr 8) and 0xff).toByte()
        out[26] = ((sampleRate shr 16) and 0xff).toByte(); out[27] = ((sampleRate shr 24) and 0xff).toByte()
        out[28] = (byteRate and 0xff).toByte(); out[29] = ((byteRate shr 8) and 0xff).toByte()
        out[30] = ((byteRate shr 16) and 0xff).toByte(); out[31] = ((byteRate shr 24) and 0xff).toByte()
        out[32] = 2; out[34] = 16
        out[36] = 'd'.code.toByte(); out[37] = 'a'.code.toByte(); out[38] = 't'.code.toByte(); out[39] = 'a'.code.toByte()
        out[40] = (pcmSize and 0xff).toByte(); out[41] = ((pcmSize shr 8) and 0xff).toByte()
        out[42] = ((pcmSize shr 16) and 0xff).toByte(); out[43] = ((pcmSize shr 24) and 0xff).toByte()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Omalexy Watch Bridge", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun buildNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(
            this, 0,
            Intent(this, WatchBridgeActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Omalexy Watch Bridge")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(text))
    }
}
