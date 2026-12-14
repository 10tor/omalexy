package com.omarlexy.companion

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.provider.Settings
import android.telephony.TelephonyManager
import android.util.Base64
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.URL
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

class LinkService : Service() {

    companion object {
        @Volatile
        var instance: LinkService? = null
        private const val CHANNEL_ID = "omarlexy_link"
        private const val NOTIF_ID = 1001
        private const val PREFS_NAME = "omarlexy_prefs"

        const val ACTION_CONNECT = "com.omarlexy.companion.CONNECT"
        const val ACTION_DISCOVER = "com.omarlexy.companion.DISCOVER"
        const val EXTRA_IP = "ip"
        const val EXTRA_PORT = "port"
        const val EXTRA_CODE = "code"
        const val EXTRA_FP = "fp"
    }

    private val txExecutor = Executors.newSingleThreadExecutor()
    @Volatile
    private var socket: SSLSocket? = null
    @Volatile
    private var outStream: DataOutputStream? = null
    @Volatile
    private var explicitConnectIssued = false

    private var clipboardManager: ClipboardManager? = null
    private var lastClipText = ""
    @Volatile
    private var suppressNextClipboard = false

    private val incomingFiles = ConcurrentHashMap<String, Pair<OutputStream, String>>()

    private var cameraDevice: CameraDevice? = null
    private var cameraSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var camThread: HandlerThread? = null
    private var lastFrameSentMs = 0L

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (LinkState.connected.value) {
                sendPacket(PhoneHelpers.readTelemetry(context))
            }
        }
    }

    private val callReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
            val mapped = when (state) {
                TelephonyManager.EXTRA_STATE_RINGING -> "ringing"
                TelephonyManager.EXTRA_STATE_IDLE -> "idle"
                else -> "offhook"
            }
            @Suppress("DEPRECATION")
            val number = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER).orEmpty()
            sendPacket(
                JSONObject()
                    .put("type", "call.event")
                    .put("state", mapped)
                    .put("number", number)
                    .put("displayName", number)
            )
        }
    }

    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        if (suppressNextClipboard) {
            suppressNextClipboard = false
            return@OnPrimaryClipChangedListener
        }
        val clip = clipboardManager?.primaryClip ?: return@OnPrimaryClipChangedListener
        if (clip.itemCount == 0) return@OnPrimaryClipChangedListener
        val text = clip.getItemAt(0).coerceToText(this)?.toString().orEmpty()
        if (text.isNotEmpty() && text != lastClipText && LinkState.connected.value) {
            lastClipText = text
            sendPacket(JSONObject().put("type", "clipboard.push").put("text", text))
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        createNotificationChannel()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, buildNotification("Ready to connect"), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIF_ID, buildNotification("Ready to connect"))
            }
        } catch (e: Exception) {
            LinkState.statusText.value = "Service notice: ${e.message}"
        }

        clipboardManager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboardManager?.addPrimaryClipChangedListener(clipListener)

        ContextCompat.registerReceiver(
            this, batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_EXPORTED
        )
        ContextCompat.registerReceiver(
            this, callReceiver, IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED
        )

        Handler(mainLooper).postDelayed({
            if (!explicitConnectIssued && !LinkState.connected.value) {
                autoReconnectIfPaired()
            }
        }, 250)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISCOVER -> discoverOnLan()
            ACTION_CONNECT -> {
                explicitConnectIssued = true
                val ip = intent.getStringExtra(EXTRA_IP).orEmpty()
                val port = intent.getIntExtra(EXTRA_PORT, 45921)
                val code = intent.getStringExtra(EXTRA_CODE).orEmpty()
                val fp = intent.getStringExtra(EXTRA_FP).orEmpty()
                if (ip.isNotEmpty()) {
                    connectAndPair(ip, port, code, fp)
                }
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        instance = null
        stopCameraStream()
        PhoneHelpers.stopFindPhoneAlarm(this)
        try {
            unregisterReceiver(batteryReceiver)
        } catch (_: Exception) {
        }
        try {
            unregisterReceiver(callReceiver)
        } catch (_: Exception) {
        }
        clipboardManager?.removePrimaryClipChangedListener(clipListener)
        disconnect()
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Omarlexy Link", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun buildNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Omarlexy")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_omarlexy)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    private fun deviceId(): String {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        var id = prefs.getString("device_id", null)
        if (id == null) {
            id = Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID)
                ?: UUID.randomUUID().toString()
            prefs.edit().putString("device_id", id).apply()
        }
        return id
    }

    private fun friendlyDeviceName(): String {
        val sysName = try {
            Settings.Global.getString(contentResolver, "device_name")
        } catch (_: Exception) {
            null
        }
        return sysName?.takeIf { it.isNotBlank() } ?: Build.MODEL.orEmpty().ifBlank { "Android Device" }
    }

    fun fetchHttpInfo(urlString: String, onResult: (JSONObject?) -> Unit) {
        Thread {
            var res: JSONObject? = null
            try {
                val u = URL(urlString)
                val infoUrl = URL(u.protocol, u.host, if (u.port > 0) u.port else 45922, "/api/info")
                val conn = (infoUrl.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 3000
                    readTimeout = 3000
                }
                if (conn.responseCode == 200) {
                    val txt = conn.inputStream.bufferedReader().readText()
                    res = JSONObject(txt)
                }
                conn.disconnect()
            } catch (_: Exception) {
            }
            Handler(mainLooper).post { onResult(res) }
        }.start()
    }

    fun discoverOnLan() {
        LinkState.statusText.value = "Scanning Wi-Fi for Omarchy laptops..."
        Thread {
            val seen = HashSet<String>()
            val found = ArrayList<DiscoveredHost>()
            val wifiMgr = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val lock = wifiMgr?.createMulticastLock("omarlexy_discover")?.apply {
                setReferenceCounted(false)
                acquire()
            }
            try {
                DatagramSocket().use { udp ->
                    udp.broadcast = true
                    udp.soTimeout = 1500
                    val msg = "OMARLEXY_DISCOVER".toByteArray()

                    val targets = LinkedHashSet<InetAddress>()
                    targets.add(InetAddress.getByName("255.255.255.255"))
                    try {
                        val ifaces = NetworkInterface.getNetworkInterfaces()
                        while (ifaces.hasMoreElements()) {
                            val iface = ifaces.nextElement()
                            if (!iface.isUp || iface.isLoopback) continue
                            for (ia in iface.interfaceAddresses) {
                                val bcast = ia.broadcast
                                if (bcast is Inet4Address) targets.add(bcast)
                            }
                        }
                    } catch (_: Exception) {
                    }

                    for (addr in targets) {
                        try {
                            udp.send(DatagramPacket(msg, msg.size, addr, 45920))
                        } catch (_: Exception) {
                        }
                    }

                    val buf = ByteArray(4096)
                    val deadline = System.currentTimeMillis() + 1600
                    while (System.currentTimeMillis() < deadline) {
                        try {
                            val pkt = DatagramPacket(buf, buf.size)
                            udp.receive(pkt)
                            val json = JSONObject(String(pkt.data, 0, pkt.length, Charsets.UTF_8))
                            if (json.optString("type") == "omarlexy.beacon") {
                                val ip = json.optString("ip", pkt.address.hostAddress ?: "")
                                val port = json.optInt("tlsPort", 45921)
                                if (seen.add("$ip:$port")) {
                                    found.add(
                                        DiscoveredHost(
                                            host = json.optString("host", "Omarchy"),
                                            ip = ip,
                                            tlsPort = port,
                                            httpPort = json.optInt("httpPort", 45922),
                                            fingerprint = json.optString("fingerprint", ""),
                                            user = json.optString("user", "")
                                        )
                                    )
                                }
                            }
                        } catch (_: Exception) {
                            break
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                try {
                    lock?.release()
                } catch (_: Exception) {
                }
            }
            LinkState.discoveredHosts.value = found
            LinkState.statusText.value = if (found.isEmpty()) {
                "No laptops answered on Wi-Fi (port 45920/udp) — enter IP & code or scan QR"
            } else {
                "Found ${found.size} Omarchy laptop(s) on Wi-Fi"
            }
        }.start()
    }

    private fun autoReconnectIfPaired() {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        val ip = prefs.getString("last_ip", null) ?: return
        val port = prefs.getInt("last_port", 45921)
        val token = prefs.getString("device_token", null) ?: return
        val fp = prefs.getString("fingerprint", "").orEmpty()
        connectAndPair(ip, port, "", fp, token)
    }

    fun connectAndPair(
        ip: String,
        port: Int,
        code: String,
        expectedFingerprint: String = "",
        existingToken: String = ""
    ) {
        explicitConnectIssued = true
        disconnect()
        LinkState.statusText.value = "Connecting to $ip:$port..."
        Thread {
            var mySock: SSLSocket? = null
            try {
                val trustMgr = object : X509TrustManager {
                    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                        if (chain.isNullOrEmpty()) throw CertificateException("No certificate")
                        if (expectedFingerprint.isNotEmpty()) {
                            val digest = MessageDigest.getInstance("SHA-256").digest(chain[0].encoded)
                            val hex = digest.joinToString("") { "%02x".format(it) }
                            if (!hex.equals(expectedFingerprint, ignoreCase = true)) {
                                throw CertificateException("Certificate fingerprint mismatch")
                            }
                        }
                    }
                    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                }

                val ctx = SSLContext.getInstance("TLS")
                ctx.init(null, arrayOf<TrustManager>(trustMgr), null)
                val sock = ctx.socketFactory.createSocket() as SSLSocket
                sock.connect(InetSocketAddress(ip, port), 5000)
                sock.startHandshake()

                mySock = sock
                socket = sock
                outStream = DataOutputStream(sock.outputStream)

                val req = JSONObject()
                    .put("type", "pair.request")
                    .put("deviceId", deviceId())
                    .put("deviceName", friendlyDeviceName())
                    .put("model", "${Build.MANUFACTURER} ${Build.MODEL}")
                if (code.isNotEmpty()) req.put("code", code)
                if (existingToken.isNotEmpty()) req.put("deviceToken", existingToken)

                writeFrameSync(req)

                val input = DataInputStream(sock.inputStream)
                while (true) {
                    val len = input.readInt()
                    if (len <= 0 || len > 16 * 1024 * 1024) break
                    val buf = ByteArray(len)
                    input.readFully(buf)
                    val obj = JSONObject(String(buf, Charsets.UTF_8))
                    handlePacket(ip, port, expectedFingerprint, obj)
                }
            } catch (e: Exception) {
                if (socket === mySock || socket == null) {
                    val msg = e.message ?: "error"
                    LinkState.statusText.value = if (msg.contains("timed out", true) || msg.contains("refused", true)) {
                        "Cannot reach $ip:$port — check Omarlexy is open & ports 45920-45922 are allowed"
                    } else {
                        "Disconnected: $msg"
                    }
                }
            } finally {
                if (socket === mySock || socket == null) {
                    LinkState.connected.value = false
                    LinkState.unlocked.value = false
                    LinkState.authPending.value = false
                    LinkState.authToken.value = ""
                    LinkState.ptyOpen.value = false
                    LinkState.liveScreenActive.value = false
                    updateNotification("Disconnected")
                }
            }
        }.start()
    }

    fun disconnect() {
        val old = socket
        socket = null
        outStream = null
        try {
            old?.close()
        } catch (_: Exception) {
        }
        LinkState.connected.value = false
        LinkState.unlocked.value = false
        LinkState.authPending.value = false
        LinkState.authToken.value = ""
        LinkState.ptyOpen.value = false
        LinkState.liveScreenActive.value = false
    }

    @Synchronized
    private fun writeFrameSync(obj: JSONObject) {
        val os = outStream ?: return
        val bytes = obj.toString().toByteArray(Charsets.UTF_8)
        os.writeInt(bytes.size)
        os.write(bytes)
        os.flush()
    }

    fun sendPacket(obj: JSONObject) {
        txExecutor.execute {
            try {
                writeFrameSync(obj)
            } catch (_: Exception) {
            }
        }
    }

    fun sendPrivilegedPacket(obj: JSONObject) {
        val token = LinkState.authToken.value
        if (token.isEmpty()) return
        obj.put("authToken", token)
        sendPacket(obj)
    }

    fun authenticateLaptop(password: String) {
        LinkState.authError.value = ""
        LinkState.authPending.value = true
        sendPacket(JSONObject().put("type", "auth.login").put("password", password))
    }

    fun lockLaptopControl() {
        sendPacket(JSONObject().put("type", "auth.logout"))
        LinkState.unlocked.value = false
        LinkState.authPending.value = false
        LinkState.authToken.value = ""
        LinkState.ptyOpen.value = false
        LinkState.liveScreenActive.value = false
    }

    fun saveBitmapToDownloads(bmp: Bitmap, prefix: String = "OmarchyScreen"): String? {
        return try {
            val name = "${prefix}_${System.currentTimeMillis()}.png"
            val (stream, desc) = PhoneHelpers.createDownloadOutputStream(this, name)
            stream?.use { os ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, os)
                os.flush()
            }
            desc
        } catch (_: Exception) {
            null
        }
    }

    fun sendUriFiles(uris: List<Uri>) {
        Thread {
            for (uri in uris) {
                try {
                    val (name, size) = PhoneHelpers.queryDisplayNameAndSize(this, uri)
                    val id = UUID.randomUUID().toString()
                    sendPacket(
                        JSONObject()
                            .put("type", "file.offer")
                            .put("id", id)
                            .put("name", name)
                            .put("size", if (size >= 0) size else 0L)
                    )
                    contentResolver.openInputStream(uri)?.use { stream ->
                        val buf = ByteArray(192 * 1024)
                        while (true) {
                            val n = stream.read(buf)
                            if (n <= 0) break
                            val slice = if (n == buf.size) buf else buf.copyOf(n)
                            val b64 = Base64.encodeToString(slice, Base64.NO_WRAP)
                            writeFrameSync(
                                JSONObject()
                                    .put("type", "file.chunk")
                                    .put("id", id)
                                    .put("dataBase64", b64)
                            )
                        }
                    }
                    sendPacket(JSONObject().put("type", "file.complete").put("id", id))
                } catch (_: Exception) {
                }
            }
        }.start()
    }

    private fun handlePacket(ip: String, port: Int, fingerprint: String, obj: JSONObject) {
        when (obj.optString("type")) {
            "pair.result" -> {
                if (obj.optBoolean("ok")) {
                    val token = obj.optString("deviceToken")
                    val host = obj.optString("host", "Omarchy")
                    getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                        .putString("last_ip", ip)
                        .putInt("last_port", port)
                        .putString("device_token", token)
                        .putString("fingerprint", fingerprint)
                        .apply()

                    LinkState.connected.value = true
                    LinkState.pairedHostName.value = host
                    LinkState.pairedIp.value = ip
                    LinkState.pairedPort.value = port
                    LinkState.statusText.value = "Connected to $host"
                    updateNotification("Connected to $host")
                    sendPacket(PhoneHelpers.readTelemetry(this))
                } else {
                    LinkState.statusText.value = obj.optString("error", "Pairing failed")
                    disconnect()
                }
            }
            "theme.palette" -> {
                LinkState.laptopTheme.value = obj
            }
            "auth.result" -> {
                LinkState.authPending.value = false
                if (obj.optBoolean("ok")) {
                    LinkState.authToken.value = obj.optString("authToken")
                    LinkState.unlockedUser.value = obj.optString("user")
                    LinkState.unlocked.value = true
                    LinkState.authError.value = ""
                    sendPrivilegedPacket(JSONObject().put("type", "system.stats_req"))
                    sendPrivilegedPacket(JSONObject().put("type", "system.commands_req"))
                    sendPrivilegedPacket(JSONObject().put("type", "omarchy.menu_list").put("parent", "root"))
                } else {
                    LinkState.unlocked.value = false
                    LinkState.authToken.value = ""
                    LinkState.authError.value = obj.optString("error", "Incorrect laptop password")
                }
            }
            "auth.required", "auth.revoked" -> {
                LinkState.unlocked.value = false
                LinkState.authPending.value = false
                LinkState.authToken.value = ""
                LinkState.ptyOpen.value = false
                LinkState.liveScreenActive.value = false
                LinkState.authError.value = obj.optString("reason", "Locked")
            }
            "pty.opened" -> LinkState.ptyOpen.value = true
            "pty.exited" -> {
                val sid = obj.optString("sessionId")
                val code = obj.optInt("exitCode")
                if (sid == "omarchy") {
                    LinkState.appendOmarchyTerm("\n[Finished (exit $code)]\n")
                } else {
                    LinkState.ptyOpen.value = false
                    LinkState.appendTerminal("\n[Shell exited ($code)]\n")
                }
            }
            "pty.output" -> {
                val sid = obj.optString("sessionId")
                val raw = Base64.decode(obj.optString("dataBase64"), Base64.DEFAULT)
                val txt = String(raw, Charsets.UTF_8)
                if (sid == "omarchy") {
                    LinkState.appendOmarchyTerm(txt)
                } else {
                    LinkState.appendTerminal(txt)
                }
            }
            "omarchy.term_started" -> {
                LinkState.startOmarchyTerm(
                    obj.optString("title", "Omarchy Task"),
                    obj.optString("command", "")
                )
            }
            "system.stats" -> {
                LinkState.laptopStats.value = obj
                obj.optJSONObject("media")?.let { LinkState.mediaState.value = it }
                if (obj.has("midiAvailable")) {
                    LinkState.midiAvailable.value = obj.optBoolean("midiAvailable", false)
                }
            }
            "media.state" -> {
                LinkState.mediaState.value = obj
            }
            "screen.status" -> {
                LinkState.liveScreenActive.value = obj.optBoolean("active", false)
                LinkState.liveScreenError.value = obj.optString("error", "")
            }
            "screen.frame" -> {
                val b64 = obj.optString("jpegBase64")
                if (b64.isNotEmpty()) {
                    val bytes = Base64.decode(b64, Base64.DEFAULT)
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    if (bmp != null) {
                        LinkState.liveScreenBitmap.value = bmp
                        LinkState.liveScreenActive.value = true
                    }
                }
            }
            "omarchy.menu_resp" -> {
                if (obj.optBoolean("ok")) {
                    LinkState.omarchyMenuError.value = ""
                    LinkState.omarchyMenuParent.value = obj.optString("parent", "root")
                    val arr = obj.optJSONArray("items") ?: JSONArray()
                    val list = ArrayList<OmarchyMenuEntry>(arr.length())
                    for (i in 0 until arr.length()) {
                        val it = arr.getJSONObject(i)
                        list.add(
                            OmarchyMenuEntry(
                                id = it.optString("id"),
                                parent = it.optString("parent"),
                                kind = it.optString("kind"),
                                hasChildren = it.optBoolean("hasChildren", false),
                                label = it.optString("label"),
                                description = it.optString("description"),
                            )
                        )
                    }
                    LinkState.omarchyMenuItems.value = list
                } else {
                    LinkState.omarchyMenuError.value = obj.optString("error", "Menu unavailable")
                }
            }
            "omarchy.menu_exec_resp" -> {
                if (obj.optBoolean("ok")) {
                    LinkState.omarchyMenuNotice.value = "Ran: ${obj.optString("label")}"
                } else {
                    LinkState.omarchyMenuNotice.value = obj.optString("error", "Failed")
                }
            }
            "system.commands" -> {
                val arr = obj.optJSONArray("commands") ?: JSONArray()
                val list = ArrayList<RemoteCommand>(arr.length())
                for (i in 0 until arr.length()) {
                    val item = arr.getJSONObject(i)
                    list.add(RemoteCommand(item.optString("id"), item.optString("label"), item.optString("command")))
                }
                LinkState.customCommands.value = list
            }
            "system.screenshot_resp" -> {
                if (obj.optBoolean("ok")) {
                    val bytes = Base64.decode(obj.optString("pngBase64"), Base64.DEFAULT)
                    LinkState.laptopScreenshot.value = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                }
            }
            "clipboard.push" -> {
                val text = obj.optString("text")
                if (text.isNotEmpty() && text != lastClipText) {
                    lastClipText = text
                    suppressNextClipboard = true
                    Handler(mainLooper).post {
                        clipboardManager?.setPrimaryClip(ClipData.newPlainText("Omarlexy", text))
                    }
                }
            }
            "share.url" -> {
                val url = obj.optString("url")
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    val i = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(i)
                }
            }
            "find.phone" -> {
                if (obj.optBoolean("active", true)) {
                    PhoneHelpers.startFindPhoneAlarm(this)
                } else {
                    PhoneHelpers.stopFindPhoneAlarm(this)
                }
            }
            "file.offer" -> {
                val id = obj.optString("id")
                val name = obj.optString("name", "transfer.bin")
                val (stream, savedDesc) = PhoneHelpers.createDownloadOutputStream(this, name)
                if (stream != null) {
                    incomingFiles[id] = Pair(stream, savedDesc)
                }
            }
            "file.chunk" -> {
                val id = obj.optString("id")
                val entry = incomingFiles[id] ?: return
                val bytes = Base64.decode(obj.optString("dataBase64"), Base64.DEFAULT)
                entry.first.write(bytes)
            }
            "file.complete" -> {
                val id = obj.optString("id")
                val entry = incomingFiles.remove(id) ?: return
                try {
                    entry.first.flush()
                    entry.first.close()
                } catch (_: Exception) {
                }
                LinkState.statusText.value = "Saved ${entry.second}"
            }
            "fs.list" -> {
                val path = obj.optString("path", "/sdcard")
                val entries = PhoneHelpers.listDirectory(path)
                sendPacket(
                    JSONObject()
                        .put("type", "fs.list_resp")
                        .put("path", path)
                        .put("entries", entries)
                )
            }
            "fs.download" -> {
                val path = obj.optString("path")
                val f = File(path)
                if (f.exists() && f.isFile) {
                    sendUriFiles(listOf(Uri.fromFile(f)))
                }
            }
            "notification.reply" -> {
                OmarlexyNotificationListener.reply(obj.optString("key"), obj.optString("text"))
            }
            "sms.threads" -> {
                sendPacket(
                    JSONObject()
                        .put("type", "sms.threads_resp")
                        .put("threads", PhoneHelpers.readSmsThreads(this))
                )
            }
            "sms.send" -> {
                PhoneHelpers.sendSms(this, obj.optString("address"), obj.optString("body"))
            }
            "camera.stream" -> {
                if (obj.optBoolean("active")) {
                    startCameraStream(obj.optString("facing", "back"))
                } else {
                    stopCameraStream()
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startCameraStream(facing: String) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            return
        }
        stopCameraStream()
        val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val targetFacing = if (facing == "front") CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
        val camId = cm.cameraIdList.firstOrNull { id ->
            cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == targetFacing
        } ?: cm.cameraIdList.firstOrNull() ?: return

        val thread = HandlerThread("OmarlexyCam").also { it.start() }
        camThread = thread
        val handler = Handler(thread.looper)

        val reader = ImageReader.newInstance(640, 480, ImageFormat.JPEG, 2)
        imageReader = reader
        reader.setOnImageAvailableListener({ r ->
            val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val now = System.currentTimeMillis()
                if (now - lastFrameSentMs >= 100) {
                    lastFrameSentMs = now
                    val buf = img.planes[0].buffer
                    val bytes = ByteArray(buf.remaining())
                    buf.get(bytes)
                    val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                    sendPacket(JSONObject().put("type", "camera.frame").put("jpegBase64", b64))
                }
            } finally {
                img.close()
            }
        }, handler)

        cm.openCamera(camId, object : CameraDevice.StateCallback() {
            override fun onOpened(device: CameraDevice) {
                cameraDevice = device
                try {
                    val req = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                        addTarget(reader.surface)
                    }
                    @Suppress("DEPRECATION")
                    device.createCaptureSession(listOf(reader.surface), object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(session: CameraCaptureSession) {
                            cameraSession = session
                            try {
                                session.setRepeatingRequest(req.build(), null, handler)
                            } catch (_: Exception) {
                            }
                        }
                        override fun onConfigureFailed(session: CameraCaptureSession) {}
                    }, handler)
                } catch (_: Exception) {
                }
            }
            override fun onDisconnected(device: CameraDevice) { device.close() }
            override fun onError(device: CameraDevice, error: Int) { device.close() }
        }, handler)
    }

    private fun stopCameraStream() {
        try {
            cameraSession?.close()
            cameraDevice?.close()
            imageReader?.close()
            camThread?.quitSafely()
        } catch (_: Exception) {
        }
        cameraSession = null
        cameraDevice = null
        imageReader = null
        camThread = null
    }
}
