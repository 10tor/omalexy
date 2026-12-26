package com.omalexy.companion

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
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.ImageReader
import android.media.MediaRecorder
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.telephony.TelephonyManager
import android.util.Base64
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.URL
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

class LinkService : Service() {

    companion object {
        @Volatile
        var instance: LinkService? = null
        private const val CHANNEL_ID = "omalexy_link"
        private const val CHANNEL_LAPTOP_ID = "omalexy_laptop_notifs"
        private const val CHANNEL_BIO_ID = "omalexy_bio_alert_v2"
        private const val NOTIF_ID = 1001
        private const val BIO_NOTIF_ID = 1002
        private const val PREFS_NAME = "omalexy_prefs"

        const val ACTION_CONNECT = "com.omalexy.companion.CONNECT"
        const val ACTION_DISCOVER = "com.omalexy.companion.DISCOVER"
        const val ACTION_WIDGET_CMD = "com.omalexy.companion.WIDGET_CMD"
        const val ACTION_DENY_BIO = "com.omalexy.companion.DENY_BIO"
        const val EXTRA_IP = "ip"
        const val EXTRA_PORT = "port"
        const val EXTRA_CODE = "code"
        const val EXTRA_FP = "fp"
        const val EXTRA_TRIGGER_BIO = "trigger_bio_unlock"
        const val EXTRA_APPROVE_CAMERA = "approve_camera_stream"
        const val EXTRA_OPEN_TAB = "open_tab"
        const val EXTRA_WIDGET_CMD = "widget_cmd"
    }

    private val bulkRxExecutor = Executors.newSingleThreadExecutor()
    private val screenDecodeExecutor = Executors.newSingleThreadExecutor()
    private val watchDecodeExecutor = Executors.newSingleThreadExecutor()
    private val controlTxQueue = LinkedBlockingQueue<JSONObject>()
    private val bulkTxQueue = LinkedBlockingQueue<JSONObject>()
    private val bulkQueueLock = Object()
    private val micTxLock = Any()
    private val micTxQueue = ArrayDeque<JSONObject>(16)
    private val pendingCameraFrame = AtomicReference<JSONObject?>(null)
    private val txSignal = Object()
    @Volatile
    private var txRunning = true
    private val txThread = Thread({
        var mediaBurst = 0
        while (txRunning) {
            var next: JSONObject? = controlTxQueue.poll()
            if (next == null) {
                if (mediaBurst >= 4 && !bulkTxQueue.isEmpty()) {
                    next = pollBulkFrame()
                    mediaBurst = 0
                }
            }
            if (next == null) {
                val media = pollMicFrame() ?: pendingCameraFrame.getAndSet(null)
                if (media != null) {
                    next = media
                    mediaBurst++
                } else {
                    next = pollBulkFrame()
                    mediaBurst = 0
                }
            }
            if (next != null) {
                try {
                    writeFrameSync(next)
                } catch (_: Exception) {
                }
                continue
            }
            synchronized(txSignal) {
                if (txRunning && controlTxQueue.isEmpty() && bulkTxQueue.isEmpty() &&
                    pendingCameraFrame.get() == null && synchronized(micTxLock) { micTxQueue.isEmpty() }
                ) {
                    try {
                        txSignal.wait(250L)
                    } catch (_: InterruptedException) {
                    }
                }
            }
        }
    }, "omalexy-tx").apply { isDaemon = true; start() }
    private val pendingScreenFrame = AtomicReference<ByteArray?>(null)
    private val pendingWatchFrame = AtomicReference<ByteArray?>(null)
    private val screenDecodeScheduled = AtomicBoolean(false)
    private val watchDecodeScheduled = AtomicBoolean(false)
    private val screenBitmapPool = arrayOfNulls<Bitmap>(3)
    private val watchBitmapPool = arrayOfNulls<Bitmap>(3)
    private var screenPoolIdx = 0
    private var watchPoolIdx = 0
    private val autoReconnectRunning = AtomicBoolean(false)
    private val discoverLock = Any()
    @Volatile
    private var cachedSavedLaptops: JSONArray? = null
    @Volatile
    private var hasSavedTokenCache: Boolean? = null
    @Volatile
    private var hasSavedLaptopsCache: Boolean? = null
    @Volatile
    private var skipFastReconnectOnce: Boolean = false
    private val pendingScreenFrameB64 = AtomicReference<String?>(null)
    private val pendingWatchFrameB64 = AtomicReference<String?>(null)
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var socket: SSLSocket? = null
    @Volatile
    private var outStream: DataOutputStream? = null
    @Volatile
    private var explicitConnectIssued = false
    @Volatile
    private var userDisconnected = false
    @Volatile
    private var connectingNow = false
    private val connectAttemptSeq = AtomicLong(0L)
    @Volatile
    private var reconnectScheduled = false
    private var reconnectBackoffMs = 2000L
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private var clipboardManager: ClipboardManager? = null
    private var lastClipText = ""
    private var lastClipImageHash = ""
    @Volatile
    private var suppressNextClipboard = false

    @Volatile
    private var wifiMicRunning = false
    private var wifiMicThread: Thread? = null
    private var audioRecord: AudioRecord? = null
    @Volatile
    private var lastCallNumber = ""
    @Volatile
    private var lastCallDisplayName = ""

    private val incomingFiles = ConcurrentHashMap<String, Pair<OutputStream, String>>()
    private val cameraGen = AtomicLong(0L)
    private val wifiMicLock = Any()
    private val wifiMicGen = AtomicLong(0L)
    private val tokenKeyLock = Any()
    @Volatile
    private var cachedTokenKey: SecretKey? = null
    private val unlockRateLock = Any()
    private var fsUnlockFailures = 0
    private var fsUnlockLockedUntilMs = 0L
    private var cameraUnlockFailures = 0
    private var cameraUnlockLockedUntilMs = 0L

    private fun checkUnlockBackoff(isCamera: Boolean): Long = synchronized(unlockRateLock) {
        val now = android.os.SystemClock.elapsedRealtime()
        val until = if (isCamera) cameraUnlockLockedUntilMs else fsUnlockLockedUntilMs
        if (until > now) ((until - now) + 999L) / 1000L else 0L
    }

    private fun recordUnlockFailure(isCamera: Boolean): Long = synchronized(unlockRateLock) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (isCamera) {
            cameraUnlockFailures++
            if (cameraUnlockFailures >= 5) {
                cameraUnlockLockedUntilMs = now + 30_000L
                cameraUnlockFailures = 0
                return 30L
            }
        } else {
            fsUnlockFailures++
            if (fsUnlockFailures >= 5) {
                fsUnlockLockedUntilMs = now + 30_000L
                fsUnlockFailures = 0
                return 30L
            }
        }
        0L
    }

    private fun resetUnlockFailures(isCamera: Boolean) = synchronized(unlockRateLock) {
        if (isCamera) {
            cameraUnlockFailures = 0
            cameraUnlockLockedUntilMs = 0L
        } else {
            fsUnlockFailures = 0
            fsUnlockLockedUntilMs = 0L
        }
    }

    private var cameraDevice: CameraDevice? = null
    private var cameraSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var camThread: HandlerThread? = null
    private var lastFrameSentMs = 0L
    private var lastBatteryLevel = -1
    private var lastBatteryCharging = false
    private var lastTelemetryPushMs = 0L
    private var lastWidgetRefreshMs = 0L
    private var lastWidgetSig = ""

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!LinkState.connected.value) return
            val level = intent.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            val pct = if (level >= 0) (level * 100) / scale else -1
            val status = intent.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1)
            val charging = status == android.os.BatteryManager.BATTERY_STATUS_CHARGING ||
                status == android.os.BatteryManager.BATTERY_STATUS_FULL
            val now = android.os.SystemClock.elapsedRealtime()
            if (pct != lastBatteryLevel || charging != lastBatteryCharging || now - lastTelemetryPushMs >= 30_000L) {
                lastBatteryLevel = pct
                lastBatteryCharging = charging
                lastTelemetryPushMs = now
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
            val rawNumber = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER).orEmpty().trim()
            if (mapped == "idle") {
                lastCallNumber = ""
                lastCallDisplayName = ""
                OmalexyNotificationListener.clearActiveCall()
                sendPacket(
                    JSONObject()
                        .put("type", "call.event")
                        .put("state", "idle")
                        .put("number", "")
                        .put("displayName", "")
                )
                return
            }

            if (rawNumber.isNotEmpty()) {
                lastCallNumber = rawNumber
                val contact = PhoneHelpers.lookupContactName(context, rawNumber)
                lastCallDisplayName = contact.ifEmpty { rawNumber }
            }
            val number = rawNumber.ifEmpty { lastCallNumber }
            val display = lastCallDisplayName.ifEmpty { number }
            sendPacket(
                JSONObject()
                    .put("type", "call.event")
                    .put("state", mapped)
                    .put("number", number)
                    .put("displayName", display)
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
        val item = clip.getItemAt(0)
        val uri = item.uri
        if (uri != null && LinkState.connected.value) {
            val mime = contentResolver.getType(uri).orEmpty()
            if (mime.startsWith("image/")) {
                Thread {
                    try {
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        contentResolver.openInputStream(uri)?.use { stream ->
                            BitmapFactory.decodeStream(stream, null, bounds)
                        }
                        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@Thread
                        var sample = 1
                        while (bounds.outWidth / sample > 3840 || bounds.outHeight / sample > 3840) {
                            sample *= 2
                        }
                        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                        val bmp = contentResolver.openInputStream(uri)?.use { stream ->
                            BitmapFactory.decodeStream(stream, null, opts)
                        } ?: return@Thread
                        val scaled = if (bmp.width > 1920 || bmp.height > 1920) {
                            val ratio = minOf(1920f / bmp.width, 1920f / bmp.height)
                            Bitmap.createScaledBitmap(bmp, (bmp.width * ratio).toInt().coerceAtLeast(1), (bmp.height * ratio).toInt().coerceAtLeast(1), true)
                        } else bmp
                        val out = ByteArrayOutputStream(64 * 1024)
                        scaled.compress(Bitmap.CompressFormat.JPEG, 85, out)
                        if (scaled !== bmp) bmp.recycle()
                        scaled.recycle()
                        val imgBytes = out.toByteArray()
                        if (imgBytes.size <= 4 * 1024 * 1024) {
                            val hash = MessageDigest.getInstance("SHA-256").digest(imgBytes)
                                .joinToString("") { "%02x".format(it) }
                            if (hash != lastClipImageHash) {
                                lastClipImageHash = hash
                                sendBulkPacket(
                                    JSONObject()
                                        .put("type", "clipboard.image")
                                        .put("mime", "image/jpeg")
                                        .put("hash", hash)
                                        .put("dataBase64", Base64.encodeToString(imgBytes, Base64.NO_WRAP))
                                )
                            }
                        }
                    } catch (_: Exception) {
                    }
                }.start()
                return@OnPrimaryClipChangedListener
            }
        }
        val text = item.coerceToText(this)?.toString().orEmpty()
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
            this, batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED
        )
        ContextCompat.registerReceiver(
            this, callReceiver, IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED
        )

        registerWifiCallback()
        LinkState.savedHostHint.value = lastSavedHost()

        mainHandler.postDelayed({
            if (!explicitConnectIssued && !LinkState.connected.value && !userDisconnected) {
                triggerReconnectNow()
            }
        }, 200)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISCOVER -> discoverOnLan()
            ACTION_WIDGET_CMD -> handleWidgetCommand(intent.getStringExtra(EXTRA_WIDGET_CMD).orEmpty())
            ACTION_DENY_BIO -> {
                val nonce = LinkState.pendingAuthNonce.value
                val purpose = LinkState.pendingAuthPurpose.value
                val cmd = LinkState.pendingAuthCommand.value
                LinkState.pendingAuthNonce.value = ""
                if (nonce.isNotEmpty()) {
                    sendPacket(
                        JSONObject()
                            .put("type", "auth.challenge_resp")
                            .put("nonce", nonce)
                            .put("purpose", purpose)
                            .put("command", cmd)
                            .put("ok", false)
                            .put("error", "Denied from notification")
                    )
                }
                try { getSystemService(NotificationManager::class.java).cancel(BIO_NOTIF_ID) } catch (_: Exception) {}
            }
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

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Lock remote & file sessions when the user explicitly closes the app from Recents.
        if (LinkState.connected.value && LinkState.authToken.value.isNotEmpty()) {
            sendPacket(JSONObject().put("type", "auth.logout"))
        }
        LinkState.unlocked.value = false
        LinkState.authPending.value = false
        LinkState.authToken.value = ""
        LinkState.ptyOpen.value = false
        LinkState.liveScreenActive.value = false
        LinkState.watchConnected.value = false
        LinkState.watchScreenActive.value = false
        LinkState.watchScreenError.value = ""
        LinkState.fileAccessUnlocked.value = false
        LinkState.cameraAccessUnlocked.value = false
        stopCameraStream()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        instance = null
        mainHandler.removeCallbacksAndMessages(null)
        try {
            networkCallback?.let {
                (getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).unregisterNetworkCallback(it)
            }
        } catch (_: Exception) {
        }
        stopCameraStream()
        stopWifiMic()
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
        txRunning = false
        synchronized(txSignal) { txSignal.notifyAll() }
        txThread.interrupt()
        bulkRxExecutor.shutdownNow()
        screenDecodeExecutor.shutdownNow()
        watchDecodeExecutor.shutdownNow()
        PhoneHelpers.closeCachedFiles()
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Omalexy Link", NotificationManager.IMPORTANCE_LOW)
            )
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_LAPTOP_ID, "Laptop Notifications", NotificationManager.IMPORTANCE_DEFAULT)
            )
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_BIO_ID, "Laptop Sudo & Biometric Alerts", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "High-priority alerts to approve sudo and voice commands with fingerprint"
                    enableVibration(true)
                    vibrationPattern = longArrayOf(0L, 180L, 90L, 180L)
                    lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
                }
            )
        }
    }

    private fun isBiometricEnrolledForHost(hostHint: String = "", fpHint: String = ""): Boolean {
        val key = fpHint.ifBlank {
            LinkState.pairedFingerprint.value.ifBlank {
                hostHint.ifBlank { LinkState.pairedHostName.value.ifBlank { "default" } }
            }
        }
        val pwOk = LinkState.bioSessionTrusted.value || BiometricAuthHelper.isPasswordVerifiedForHost(this, key)
        return pwOk && BiometricAuthHelper.isAvailable(this) && BiometricAuthHelper.isEnrolledForHost(this, key)
    }

    fun notifyBiometricEnrolledChanged() {
        if (!LinkState.connected.value) return
        val pkt = PhoneHelpers.readTelemetry(this)
            .put("biometricEnrolled", isBiometricEnrolledForHost())
        sendPacket(pkt)
    }

    private fun buildNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Omalexy")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_omalexy_mark)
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

    private fun registerWifiCallback() {
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (!LinkState.connected.value && !userDisconnected && hasSavedLaptop()) {
                        reconnectBackoffMs = 1500L
                        mainHandler.postDelayed({ triggerReconnectNow() }, 500)
                    }
                }

                override fun onLinkPropertiesChanged(network: Network, linkProperties: android.net.LinkProperties) {
                    if (!LinkState.connected.value && !userDisconnected && hasSavedLaptop()) {
                        reconnectBackoffMs = 1500L
                        mainHandler.postDelayed({ triggerReconnectNow() }, 250)
                    }
                }

                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
                        !LinkState.connected.value && !userDisconnected && hasSavedLaptop()
                    ) {
                        reconnectBackoffMs = 1500L
                        mainHandler.postDelayed({ triggerReconnectNow() }, 200)
                    }
                }

                override fun onLost(network: Network) {
                    // Close dead socket immediately when Wi-Fi drops so we don't wait 30s on read timeout.
                    if (LinkState.connected.value && !userDisconnected) {
                        disconnectInternal(manual = false)
                        if (hasSavedLaptop()) scheduleReconnect()
                    }
                }
            }
            networkCallback = cb
            cm.registerNetworkCallback(req, cb)
        } catch (_: Exception) {
        }
    }

    private fun getOrCreateTokenKey(): SecretKey {
        cachedTokenKey?.let { return it }
        synchronized(tokenKeyLock) {
            cachedTokenKey?.let { return it }
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val existing = ks.getKey("omalexy_token_key", null) as? SecretKey
            if (existing != null) {
                cachedTokenKey = existing
                return existing
            }
            val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            val spec = KeyGenParameterSpec.Builder(
                "omalexy_token_key",
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            kg.init(spec)
            return kg.generateKey().also { cachedTokenKey = it }
        }
    }

    private fun encryptSecret(plain: String): String? = try {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateTokenKey())
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val ivB64 = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        val ctB64 = Base64.encodeToString(ct, Base64.NO_WRAP)
        "v1:$ivB64:$ctB64"
    } catch (_: Exception) {
        null
    }

    private fun readSecretPref(prefs: android.content.SharedPreferences, key: String): String? {
        val raw = prefs.getString(key, null) ?: return null
        if (!raw.startsWith("v1:")) return raw
        val parts = raw.split(':', limit = 3)
        if (parts.size != 3) return null
        return try {
            val iv = Base64.decode(parts[1], Base64.NO_WRAP)
            val ct = Base64.decode(parts[2], Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateTokenKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    private fun loadSavedLaptops(): JSONArray {
        cachedSavedLaptops?.let { return it }
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        val raw = readSecretPref(prefs, "saved_laptops")
        val parsed = try {
            if (raw.isNullOrBlank()) JSONArray() else JSONArray(raw)
        } catch (_: Exception) {
            JSONArray()
        }
        cachedSavedLaptops = parsed
        hasSavedLaptopsCache = parsed.length() > 0
        return parsed
    }

    private fun saveLaptopRecord(host: String, ip: String, port: Int, token: String, fp: String) {
        if (token.isBlank()) return
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        val arr = loadSavedLaptops()
        val updated = JSONArray()
        val record = JSONObject()
            .put("host", host)
            .put("ip", ip)
            .put("port", port)
            .put("deviceToken", token)
            .put("fingerprint", fp)
        updated.put(record)
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val itemFp = item.optString("fingerprint")
            val itemHost = item.optString("host")
            val same = (fp.isNotBlank() && itemFp.equals(fp, ignoreCase = true)) ||
                (fp.isBlank() && itemHost.equals(host, ignoreCase = true))
            if (!same) updated.put(item)
        }
        val ed = prefs.edit()
            .putString("last_host", host)
            .putString("last_ip", ip)
            .putInt("last_port", port)
            .putString("fingerprint", fp)
        encryptSecret(token)?.let { ed.putString("device_token", it) } ?: ed.remove("device_token")
        encryptSecret(updated.toString())?.let { ed.putString("saved_laptops", it) } ?: ed.remove("saved_laptops")
        ed.apply()
        cachedSavedLaptops = updated
        hasSavedTokenCache = true
        hasSavedLaptopsCache = updated.length() > 0
        LinkState.savedHostHint.value = host
    }

    private fun clearSavedTokenFor(ip: String, fp: String) {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        val arr = loadSavedLaptops()
        val kept = JSONArray()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val itemFp = item.optString("fingerprint")
            val itemIp = item.optString("ip")
            val match = (fp.isNotBlank() && itemFp.equals(fp, ignoreCase = true)) || itemIp == ip
            if (!match) kept.put(item)
        }
        val ed = prefs.edit()
        if (kept.length() == 0) {
            ed.remove("saved_laptops")
        } else {
            encryptSecret(kept.toString())?.let { ed.putString("saved_laptops", it) } ?: ed.remove("saved_laptops")
        }
        if (prefs.getString("last_ip", "") == ip || (fp.isNotBlank() && prefs.getString("fingerprint", "").equals(fp, true))) {
            ed.remove("device_token")
        }
        ed.apply()
        cachedSavedLaptops = kept
        hasSavedLaptopsCache = kept.length() > 0
        if (prefs.getString("last_ip", "") == ip || (fp.isNotBlank() && prefs.getString("fingerprint", "").equals(fp, true))) {
            hasSavedTokenCache = false
        }
        LinkState.savedHostHint.value = lastSavedHost()
    }

    fun forgetAllLaptops() {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
            .remove("last_host")
            .remove("last_ip")
            .remove("last_port")
            .remove("device_token")
            .remove("fingerprint")
            .remove("saved_laptops")
            .apply()
        cachedSavedLaptops = JSONArray()
        hasSavedTokenCache = false
        hasSavedLaptopsCache = false
        LinkState.savedHostHint.value = ""
    }

    fun hasSavedLaptop(): Boolean {
        val tokCached = hasSavedTokenCache
        val listCached = hasSavedLaptopsCache
        if (tokCached == true || listCached == true) return true
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        val hasTok = tokCached ?: run {
            val resolved = !readSecretPref(prefs, "device_token").isNullOrEmpty()
            hasSavedTokenCache = resolved
            resolved
        }
        if (hasTok) return true
        return listCached ?: (loadSavedLaptops().length() > 0)
    }

    fun lastSavedHost(): String {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        val direct = prefs.getString("last_host", "").orEmpty()
        if (direct.isNotBlank()) return direct
        val arr = loadSavedLaptops()
        return if (arr.length() > 0) arr.optJSONObject(0)?.optString("host").orEmpty() else ""
    }

    fun savedTokenFor(fingerprint: String, host: String): String? {
        val arr = loadSavedLaptops()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val fp = item.optString("fingerprint")
            val h = item.optString("host")
            val tok = item.optString("deviceToken")
            if (tok.isBlank()) continue
            if (fingerprint.isNotBlank() && fp.equals(fingerprint, ignoreCase = true)) return tok
            if (host.isNotBlank() && h.equals(host, ignoreCase = true)) return tok
        }
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        val lastFp = prefs.getString("fingerprint", "").orEmpty()
        val lastHost = prefs.getString("last_host", "").orEmpty()
        val lastTok = readSecretPref(prefs, "device_token").orEmpty()
        if (lastTok.isNotBlank() && ((fingerprint.isNotBlank() && lastFp.equals(fingerprint, true))
                || (host.isNotBlank() && lastHost.equals(host, true)))) {
            return lastTok
        }
        return null
    }

    fun triggerReconnectNow() {
        userDisconnected = false
        reconnectBackoffMs = 2000L
        if (LinkState.connected.value || connectingNow) return
        if (!hasSavedLaptop()) return
        Thread { attemptAutoReconnectOnce() }.start()
    }

    private fun isWifiUp(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    private fun scheduleReconnect() {
        if (userDisconnected || LinkState.connected.value || !hasSavedLaptop() || reconnectScheduled) return
        reconnectScheduled = true
        val delay = reconnectBackoffMs
        reconnectBackoffMs = (reconnectBackoffMs * 2).coerceAtMost(8000L)
        mainHandler.postDelayed({
            reconnectScheduled = false
            if (!userDisconnected && !LinkState.connected.value && !connectingNow) {
                Thread {
                    if (isWifiUp()) {
                        attemptAutoReconnectOnce()
                    }
                    if (!userDisconnected && !LinkState.connected.value && !connectingNow) {
                        mainHandler.post { scheduleReconnect() }
                    }
                }.start()
            }
        }, delay)
    }

    private fun scanLanBeaconsSync(): List<DiscoveredHost> = synchronized(discoverLock) {
        val seen = HashSet<String>()
        val found = ArrayList<DiscoveredHost>()
        val wifiMgr = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val lock = wifiMgr?.createMulticastLock("omalexy_discover")?.apply {
            setReferenceCounted(false)
            acquire()
        }
        try {
            DatagramSocket().use { udp ->
                udp.broadcast = true
                udp.soTimeout = 1300
                val msg = "OMALEXY_DISCOVER".toByteArray()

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
                val deadline = System.currentTimeMillis() + 1400
                while (System.currentTimeMillis() < deadline) {
                    try {
                        val pkt = DatagramPacket(buf, buf.size)
                        udp.receive(pkt)
                        val json = JSONObject(String(pkt.data, 0, pkt.length, Charsets.UTF_8))
                        if (json.optString("type") == "omalexy.beacon") {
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
        return@synchronized found
    }

    private fun attemptAutoReconnectOnce() {
        if (LinkState.connected.value || connectingNow || userDisconnected) return
        if (!autoReconnectRunning.compareAndSet(false, true)) return
        try {
        LinkState.reconnecting.value = true
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        val lastIp = prefs.getString("last_ip", null)
        val lastPort = prefs.getInt("last_port", 45921)
        val lastTok = readSecretPref(prefs, "device_token")
        val lastFp = prefs.getString("fingerprint", "").orEmpty()
        hasSavedTokenCache = !lastTok.isNullOrEmpty()

        // 1. Fast path: try the saved IP/port directly (with pinned fingerprint) once before
        //    falling back to a ~1.4s UDP beacon scan. If that attempt fails (e.g. cert rotation
        //    or DHCP lease swap), the next reconnect runs beacon discovery to self-heal.
        if (!skipFastReconnectOnce && !lastIp.isNullOrBlank() && !lastTok.isNullOrBlank() && lastFp.isNotBlank()) {
            skipFastReconnectOnce = true
            connectAndPair(lastIp, lastPort, "", lastFp, lastTok)
            return
        }
        skipFastReconnectOnce = false

        // 2. Fallback: discover current beacons on Wi-Fi so DHCP IP changes and cert rotations heal automatically.
        val beacons = scanLanBeaconsSync()
        if (beacons.isNotEmpty()) {
            LinkState.discoveredHosts.value = beacons
            for (b in beacons) {
                val savedTok = savedTokenFor(b.fingerprint, b.host)
                if (!savedTok.isNullOrBlank()) {
                    connectAndPair(b.ip, b.tlsPort, "", b.fingerprint, savedTok)
                    return
                }
            }
        }

        // 3. Final fallback to last known IP/port directly (with pinned fingerprint).
        if (!lastIp.isNullOrBlank() && !lastTok.isNullOrBlank() && lastFp.isNotBlank()) {
            connectAndPair(lastIp, lastPort, "", lastFp, lastTok)
            return
        }

        val arr = loadSavedLaptops()
        if (arr.length() > 0) {
            val first = arr.optJSONObject(0)
            val ip = first?.optString("ip").orEmpty()
            val port = first?.optInt("port", 45921) ?: 45921
            val tok = first?.optString("deviceToken").orEmpty()
            val fp = first?.optString("fingerprint").orEmpty()
            if (ip.isNotBlank() && tok.isNotBlank()) {
                connectAndPair(ip, port, "", fp, tok)
                return
            }
        }
        LinkState.reconnecting.value = false
        } finally {
            autoReconnectRunning.set(false)
        }
    }

    fun discoverOnLan() {
        LinkState.statusText.value = "Scanning Wi-Fi for Omarchy laptops..."
        Thread {
            val found = scanLanBeaconsSync()
            LinkState.discoveredHosts.value = found
            LinkState.statusText.value = if (found.isEmpty()) {
                "No laptops answered on Wi-Fi (port 45920/udp) — enter IP & code or scan QR"
            } else {
                "Found ${found.size} Omarchy laptop(s) on Wi-Fi"
            }
        }.start()
    }

    fun connectAndPair(
        ip: String,
        port: Int,
        code: String,
        expectedFingerprint: String = "",
        existingToken: String = ""
    ) {
        val myAttempt = connectAttemptSeq.incrementAndGet()
        explicitConnectIssued = true
        userDisconnected = false
        disconnectInternal(manual = false)
        connectingNow = true
        LinkState.reconnecting.value = true
        LinkState.statusText.value = "Connecting to $ip:$port..."
        Thread {
            var mySock: SSLSocket? = null
            var serverFp = expectedFingerprint.lowercase()
            try {
                val trustMgr = object : X509TrustManager {
                    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                        if (chain.isNullOrEmpty()) throw CertificateException("No certificate")
                        val digest = MessageDigest.getInstance("SHA-256").digest(chain[0].encoded)
                        val hex = digest.joinToString("") { "%02x".format(it) }
                        if (expectedFingerprint.isNotEmpty()) {
                            val expectedBytes = expectedFingerprint.lowercase().toByteArray(Charsets.UTF_8)
                            val actualBytes = hex.toByteArray(Charsets.UTF_8)
                            if (!MessageDigest.isEqual(expectedBytes, actualBytes)) {
                                throw CertificateException("Certificate fingerprint mismatch")
                            }
                        } else if (code.isBlank()) {
                            throw CertificateException("Missing pinned certificate fingerprint")
                        }
                        serverFp = hex
                    }
                    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                }

                val ctx = SSLContext.getInstance("TLS")
                ctx.init(null, arrayOf<TrustManager>(trustMgr), null)
                val sock = ctx.socketFactory.createSocket() as SSLSocket
                val allowedProtos = sock.supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }.toTypedArray()
                if (allowedProtos.isNotEmpty()) sock.enabledProtocols = allowedProtos
                sock.tcpNoDelay = true
                sock.keepAlive = true
                sock.connect(InetSocketAddress(ip, port), 3500)
                sock.startHandshake()

                mySock = sock
                val published = synchronized(writeLock) {
                    if (connectAttemptSeq.get() != myAttempt) {
                        false
                    } else {
                        socket = sock
                        outStream = DataOutputStream(BufferedOutputStream(sock.outputStream, 16 * 1024))
                        connectingNow = false
                        true
                    }
                }
                if (!published) {
                    return@Thread
                }

                val req = JSONObject()
                    .put("type", "pair.request")
                    .put("deviceId", deviceId())
                    .put("deviceName", friendlyDeviceName())
                    .put("model", "${Build.MANUFACTURER} ${Build.MODEL}")
                    .put("biometricEnrolled", isBiometricEnrolledForHost("", serverFp))
                if (code.isNotEmpty()) req.put("code", code)
                if (existingToken.isNotEmpty()) req.put("deviceToken", existingToken)
                val savedSessionToken = LinkState.authToken.value
                val pinnedFp = LinkState.pairedFingerprint.value
                if (savedSessionToken.isNotEmpty() && pinnedFp.isNotBlank() &&
                    MessageDigest.isEqual(
                        serverFp.lowercase().toByteArray(Charsets.UTF_8),
                        pinnedFp.lowercase().toByteArray(Charsets.UTF_8)
                    )
                ) {
                    req.put("authToken", savedSessionToken)
                }

                writeFrameSync(req)

                val input = DataInputStream(BufferedInputStream(sock.inputStream, 32 * 1024))
                while (true) {
                    val len = input.readInt()
                    if (len <= 0 || len > 16 * 1024 * 1024) break
                    val buf = ByteArray(len)
                    input.readFully(buf)
                    val fastType = peekFrameTypePrefix(buf)
                    if (fastType == "screen.frame") {
                        pendingScreenFrame.set(buf)
                        scheduleRawFrameDecode(pendingScreenFrame, screenDecodeScheduled, screenDecodeExecutor, screenBitmapPool, isScreen = true) { bmp ->
                            LinkState.liveScreenBitmap.value = bmp
                            LinkState.liveScreenActive.value = true
                        }
                        continue
                    } else if (fastType == "watch.screen_frame") {
                        pendingWatchFrame.set(buf)
                        scheduleRawFrameDecode(pendingWatchFrame, watchDecodeScheduled, watchDecodeExecutor, watchBitmapPool, isScreen = false) { bmp ->
                            LinkState.watchScreenBitmap.value = bmp
                            LinkState.watchScreenActive.value = true
                        }
                        continue
                    }
                    val obj = JSONObject(String(buf, Charsets.UTF_8))
                    dispatchIncomingPacket(ip, port, serverFp, obj)
                }
            } catch (e: Exception) {
                if (connectAttemptSeq.get() == myAttempt) {
                    val msg = e.message ?: "error"
                    LinkState.statusText.value = if (msg.contains("timed out", true) || msg.contains("refused", true)) {
                        "Cannot reach $ip:$port — check Omalexy is running on laptop"
                    } else {
                        "Disconnected: $msg"
                    }
                }
            } finally {
                val sockToClose = mySock
                synchronized(writeLock) {
                    if (sockToClose != null && socket === sockToClose) {
                        socket = null
                        outStream = null
                    }
                }
                synchronized(bulkQueueLock) { bulkQueueLock.notifyAll() }
                try {
                    sockToClose?.close()
                } catch (_: Exception) {
                }
                if (connectAttemptSeq.get() == myAttempt) {
                    connectingNow = false
                    LinkState.reconnecting.value = false
                    LinkState.connected.value = false
                    LinkState.authPending.value = false
                    LinkState.fileAccessUnlocked.value = false
                    LinkState.cameraAccessUnlocked.value = false
                    LinkState.ptyOpen.value = false
                    LinkState.liveScreenActive.value = false
                    LinkState.watchConnected.value = false
                    LinkState.watchScreenActive.value = false
                    LinkState.watchScreenError.value = ""
                    stopCameraStream()
                    updateNotification("Disconnected")
                    if (!userDisconnected && hasSavedLaptop()) {
                        scheduleReconnect()
                    }
                }
            }
        }.start()
    }

    fun disconnect() {
        disconnectInternal(manual = true)
    }

    private fun disconnectInternal(manual: Boolean) {
        if (manual) {
            userDisconnected = true
            connectAttemptSeq.incrementAndGet()
            connectingNow = false
            LinkState.reconnecting.value = false
        }
        val old = synchronized(writeLock) {
            val prev = socket
            socket = null
            outStream = null
            prev
        }
        controlTxQueue.clear()
        bulkTxQueue.clear()
        synchronized(bulkQueueLock) { bulkQueueLock.notifyAll() }
        synchronized(micTxLock) { micTxQueue.clear() }
        pendingCameraFrame.set(null)
        pendingScreenFrame.set(null)
        pendingWatchFrame.set(null)
        pendingScreenFrameB64.set(null)
        pendingWatchFrameB64.set(null)
        screenDecodeExecutor.execute { for (i in screenBitmapPool.indices) screenBitmapPool[i] = null }
        watchDecodeExecutor.execute { for (i in watchBitmapPool.indices) watchBitmapPool[i] = null }
        PhoneHelpers.closeCachedFiles()
        try {
            old?.close()
        } catch (_: Exception) {
        }
        val staleTransfers = incomingFiles.values.toList()
        incomingFiles.clear()
        for (entry in staleTransfers) {
            try {
                entry.first.close()
            } catch (_: Exception) {
            }
        }
        LinkState.connected.value = false
        LinkState.authPending.value = false
        LinkState.fileAccessUnlocked.value = false
        LinkState.cameraAccessUnlocked.value = false
        if (manual) {
            LinkState.unlocked.value = false
            LinkState.authToken.value = ""
            LinkState.pendingBioEnrollPassword.value = null
            LinkState.pendingPasswordTrust.set(false)
        }
        stopCameraStream()
        LinkState.ptyOpen.value = false
        LinkState.liveScreenActive.value = false
        LinkState.watchConnected.value = false
        LinkState.watchScreenActive.value = false
        LinkState.watchScreenError.value = ""
        OmalexyWidgetUpdater.refreshAll(this)
    }

    private fun handleWidgetCommand(cmd: String) {
        if (!LinkState.connected.value) {
            triggerReconnectNow()
            return
        }
        when (cmd) {
            "push_clipboard" -> {
                val txt = clipboardManager?.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
                if (txt.isNotEmpty()) {
                    sendPacket(JSONObject().put("type", "clipboard.push").put("text", txt))
                }
                return
            }
            "ring_laptop" -> {
                sendPacket(JSONObject().put("type", "find.laptop"))
                return
            }
        }
        if (LinkState.authToken.value.isEmpty()) {
            startActivity(
                Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                }
            )
            return
        }
        when (cmd) {
            "media_prev" -> sendPrivilegedPacket(JSONObject().put("type", "system.media").put("action", "previous"))
            "media_play" -> sendPrivilegedPacket(JSONObject().put("type", "system.media").put("action", "play_pause"))
            "media_next" -> sendPrivilegedPacket(JSONObject().put("type", "system.media").put("action", "next"))
            "mute" -> sendPrivilegedPacket(JSONObject().put("type", "system.volume").put("muteToggle", true))
            "screenshot" -> sendPrivilegedPacket(JSONObject().put("type", "system.screenshot"))
            "lock" -> {
                sendPrivilegedPacket(JSONObject().put("type", "system.lock"))
                mainHandler.postDelayed({
                    sendPrivilegedPacket(JSONObject().put("type", "system.stats_req"))
                }, 450)
            }
        }
    }

    private val writeLock = Any()
    private val txWriteLock = Any()

    private fun writeFrameSync(obj: JSONObject) {
        val bytes = obj.toString().toByteArray(Charsets.UTF_8)
        // Snapshot outStream under writeLock so disconnectInternal() never blocks on stalled TLS writes.
        val os = synchronized(writeLock) { outStream } ?: return
        synchronized(txWriteLock) {
            if (synchronized(writeLock) { outStream } !== os) return
            os.writeInt(bytes.size)
            os.write(bytes)
            os.flush()
        }
    }

    private fun pollBulkFrame(): JSONObject? {
        val item = bulkTxQueue.poll()
        if (item != null && bulkTxQueue.size <= 4) {
            synchronized(bulkQueueLock) { bulkQueueLock.notifyAll() }
        }
        return item
    }

    private fun pollMicFrame(): JSONObject? {
        synchronized(micTxLock) {
            return micTxQueue.removeFirstOrNull()
        }
    }

    fun sendPacket(obj: JSONObject) {
        controlTxQueue.offer(obj)
        synchronized(txSignal) { txSignal.notify() }
    }

    fun sendBulkPacket(obj: JSONObject) {
        bulkTxQueue.offer(obj)
        synchronized(txSignal) { txSignal.notify() }
    }

    private fun sendCameraFrame(obj: JSONObject) {
        pendingCameraFrame.set(obj)
        synchronized(txSignal) { txSignal.notify() }
    }

    private fun sendMicFrame(obj: JSONObject) {
        synchronized(micTxLock) {
            while (micTxQueue.size >= 12) {
                micTxQueue.removeFirstOrNull()
            }
            micTxQueue.addLast(obj)
        }
        synchronized(txSignal) { txSignal.notify() }
    }

    // Cheaply inspects head (128 B) and tail (256 B) for `"type":"screen.frame"` /
    // `"watch.screen_frame"` (QJsonObject sorts keys alphabetically so `type` is at the tail).
    private fun extractTypeField(slice: String): String? {
        val keyIdx = slice.indexOf("\"type\"")
        if (keyIdx < 0) return null
        val colonIdx = slice.indexOf(':', keyIdx + 6)
        if (colonIdx < 0) return null
        var i = colonIdx + 1
        while (i < slice.length && (slice[i] == ' ' || slice[i] == '\t' || slice[i] == '\r' || slice[i] == '\n')) i++
        if (i >= slice.length || slice[i] != '"') return null
        val start = i + 1
        val end = slice.indexOf('"', start)
        if (end < 0) return null
        return when (slice.substring(start, end)) {
            "screen.frame" -> "screen.frame"
            "watch.screen_frame" -> "watch.screen_frame"
            else -> null
        }
    }

    private fun peekFrameTypePrefix(buf: ByteArray): String? {
        val headLimit = minOf(buf.size, 128)
        extractTypeField(String(buf, 0, headLimit, Charsets.ISO_8859_1))?.let { return it }
        if (buf.size > headLimit) {
            val tailStart = maxOf(0, buf.size - 256)
            return extractTypeField(String(buf, tailStart, buf.size - tailStart, Charsets.ISO_8859_1))
        }
        return null
    }

    private fun scheduleRawFrameDecode(
        pending: AtomicReference<ByteArray?>,
        scheduled: AtomicBoolean,
        executor: java.util.concurrent.ExecutorService,
        pool: Array<Bitmap?>,
        isScreen: Boolean,
        onBitmap: (Bitmap) -> Unit,
    ) {
        if (!scheduled.compareAndSet(false, true)) return
        val pendingB64 = if (isScreen) pendingScreenFrameB64 else pendingWatchFrameB64
        executor.execute {
            while (true) {
                try {
                    while (true) {
                        val b64Direct = pendingB64.getAndSet(null)
                        val b64 = if (b64Direct != null) {
                            b64Direct
                        } else {
                            val raw = pending.getAndSet(null) ?: break
                            JSONObject(String(raw, Charsets.UTF_8)).optString("jpegBase64")
                        }
                        if (b64.isEmpty()) continue
                        val bytes = Base64.decode(b64, Base64.DEFAULT)
                        val published = if (isScreen) LinkState.liveScreenBitmap.value else LinkState.watchScreenBitmap.value
                        val startSlot = if (isScreen) screenPoolIdx else watchPoolIdx
                        var chosenSlot = startSlot
                        var candidate: Bitmap? = null
                        // Never overwrite the Bitmap currently published to Compose/RenderThread.
                        for (offset in pool.indices) {
                            val idx = (startSlot + offset) % pool.size
                            val item = pool[idx]
                            if (item == null || (!item.isRecycled && item !== published)) {
                                chosenSlot = idx
                                candidate = item
                                break
                            }
                        }
                        val bmp = try {
                            val opts = BitmapFactory.Options().apply {
                                inMutable = true
                                if (candidate != null && !candidate.isRecycled && candidate !== published) {
                                    inBitmap = candidate
                                }
                            }
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                        } catch (_: IllegalArgumentException) {
                            val fallbackOpts = BitmapFactory.Options().apply { inMutable = true }
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, fallbackOpts)
                        }
                        if (bmp != null) {
                            pool[chosenSlot] = bmp
                            if (isScreen) {
                                screenPoolIdx = (chosenSlot + 1) % pool.size
                            } else {
                                watchPoolIdx = (chosenSlot + 1) % pool.size
                            }
                            onBitmap(bmp)
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    scheduled.set(false)
                }
                if ((pending.get() == null && pendingB64.get() == null) || !scheduled.compareAndSet(false, true)) {
                    break
                }
            }
        }
    }

    private fun dispatchIncomingPacket(ip: String, port: Int, fingerprint: String, obj: JSONObject) {
        val type = obj.optString("type")
        when (type) {
            "screen.frame" -> {
                val b64 = obj.optString("jpegBase64")
                if (b64.isNotEmpty()) {
                    pendingScreenFrameB64.set(b64)
                    scheduleRawFrameDecode(pendingScreenFrame, screenDecodeScheduled, screenDecodeExecutor, screenBitmapPool, isScreen = true) { bmp ->
                        LinkState.liveScreenBitmap.value = bmp
                        LinkState.liveScreenActive.value = true
                    }
                }
            }
            "watch.screen_frame" -> {
                val b64 = obj.optString("jpegBase64")
                if (b64.isNotEmpty()) {
                    pendingWatchFrameB64.set(b64)
                    scheduleRawFrameDecode(pendingWatchFrame, watchDecodeScheduled, watchDecodeExecutor, watchBitmapPool, isScreen = false) { bmp ->
                        LinkState.watchScreenBitmap.value = bmp
                        LinkState.watchScreenActive.value = true
                    }
                }
            }
            "file.offer", "file.chunk", "file.complete", "file.cancel",
            "fs.list", "fs.stat", "fs.read", "fs.write", "fs.mkdir",
            "fs.unlink", "fs.rmdir", "fs.rename", "fs.truncate", "fs.download", "fs.unlock", "fs.lock",
            "camera.unlock", "camera.lock", "camera.stream", "clipboard.image", "system.screenshot_resp",
            "sms.threads", "sms.messages", "events.list", "contacts.list" -> {
                bulkRxExecutor.execute {
                    try {
                        handlePacket(ip, port, fingerprint, obj)
                    } catch (_: Exception) {
                    }
                }
            }
            else -> handlePacket(ip, port, fingerprint, obj)
        }
    }

    fun sendPrivilegedPacket(obj: JSONObject) {
        val token = LinkState.authToken.value
        if (token.isEmpty()) return
        obj.put("authToken", token)
        sendPacket(obj)
    }

    fun authenticateLaptop(password: String, unlockScreen: Boolean = false) {
        LinkState.authError.value = ""
        LinkState.authPending.value = true
        sendPacket(
            JSONObject()
                .put("type", "auth.login")
                .put("password", password)
                .put("unlockScreen", unlockScreen)
        )
    }

    fun unlockLaptopScreen(password: String) {
        sendPrivilegedPacket(
            JSONObject()
                .put("type", "system.unlock_screen")
                .put("password", password)
        )
    }

    fun lockLaptopControl() {
        sendPacket(JSONObject().put("type", "auth.logout"))
        LinkState.unlocked.value = false
        LinkState.authPending.value = false
        LinkState.authToken.value = ""
        LinkState.ptyOpen.value = false
        LinkState.liveScreenActive.value = false
        LinkState.watchConnected.value = false
        LinkState.watchScreenActive.value = false
        LinkState.watchScreenError.value = ""
        OmalexyWidgetUpdater.refreshAll(this)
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

    private fun sendStreamFile(name: String, size: Long, openStream: () -> java.io.InputStream?) {
        val mySock = socket
        if (mySock == null || !txRunning || outStream == null) return
        val id = UUID.randomUUID().toString()
        sendBulkPacket(
            JSONObject()
                .put("type", "file.offer")
                .put("id", id)
                .put("name", name)
                .put("size", if (size >= 0) size else 0L)
        )
        var transferAborted = false
        try {
            val stream = openStream()
            if (stream == null) {
                transferAborted = true
            } else {
                stream.use { input ->
                    val buf = ByteArray(192 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        val b64 = Base64.encodeToString(buf, 0, n, Base64.NO_WRAP)
                        val waitStartMs = System.currentTimeMillis()
                        synchronized(bulkQueueLock) {
                            while (bulkTxQueue.size > 4 && socket === mySock && txRunning && outStream != null) {
                                val elapsed = System.currentTimeMillis() - waitStartMs
                                val remain = 5000L - elapsed
                                if (remain <= 0L) {
                                    transferAborted = true
                                    break
                                }
                                try {
                                    bulkQueueLock.wait(remain.coerceAtMost(250L))
                                } catch (_: InterruptedException) {
                                    transferAborted = true
                                    break
                                }
                            }
                        }
                        if (transferAborted || socket !== mySock || !txRunning || outStream == null) {
                            transferAborted = true
                            break
                        }
                        sendBulkPacket(
                            JSONObject()
                                .put("type", "file.chunk")
                                .put("id", id)
                                .put("dataBase64", b64)
                        )
                    }
                }
            }
        } catch (_: Exception) {
            transferAborted = true
        }
        if (!transferAborted && socket === mySock && txRunning && outStream != null) {
            sendBulkPacket(JSONObject().put("type", "file.complete").put("id", id))
        } else if (socket === mySock && txRunning && outStream != null) {
            sendBulkPacket(JSONObject().put("type", "file.cancel").put("id", id))
        }
    }

    fun sendUriFiles(uris: List<Uri>) {
        Thread {
            for (uri in uris) {
                val scheme = uri.scheme.orEmpty()
                val authority = uri.authority.orEmpty()
                if (scheme.equals("file", ignoreCase = true) ||
                    authority.equals("$packageName.fileprovider", ignoreCase = true)
                ) {
                    continue
                }
                val (name, size) = PhoneHelpers.queryDisplayNameAndSize(this, uri)
                sendStreamFile(name, size) { contentResolver.openInputStream(uri) }
            }
        }.start()
    }

    private fun handlePacket(ip: String, port: Int, fingerprint: String, obj: JSONObject) {
        when (obj.optString("type")) {
            "pair.result" -> {
                if (obj.optBoolean("ok")) {
                    val token = obj.optString("deviceToken")
                    val host = obj.optString("host", "Omarchy")
                    val prevFp = LinkState.pairedFingerprint.value
                    val prevHost = LinkState.pairedHostName.value
                    val hostChanged = (prevFp.isNotBlank() && fingerprint.isNotBlank() &&
                        !prevFp.equals(fingerprint, ignoreCase = true)) ||
                        (prevFp.isBlank() && prevHost.isNotBlank() && !prevHost.equals(host, ignoreCase = true))
                    if (hostChanged) {
                        LinkState.unlocked.value = false
                        LinkState.authToken.value = ""
                        LinkState.pendingBioEnrollPassword.value = null
                        LinkState.pendingPasswordTrust.set(false)
                        LinkState.fileAccessUnlocked.value = false
                        LinkState.cameraAccessUnlocked.value = false
                    }
                    if (token.isNotBlank()) {
                        saveLaptopRecord(host, ip, port, token, fingerprint)
                    }
                    reconnectBackoffMs = 2000L

                    val hostKey = fingerprint.ifBlank { host.ifBlank { "default" } }
                    LinkState.bioSessionTrusted.value = BiometricAuthHelper.isPasswordVerifiedForHost(this, hostKey)

                    if (obj.optBoolean("unlocked", false)) {
                        val restored = obj.optString("authToken")
                        if (restored.isNotEmpty()) {
                            LinkState.authToken.value = restored
                            LinkState.unlocked.value = true
                        }
                    } else if (hostChanged) {
                        LinkState.unlocked.value = false
                        LinkState.authToken.value = ""
                    }

                    LinkState.reconnecting.value = false
                    skipFastReconnectOnce = false
                    LinkState.connected.value = true
                    LinkState.pairedHostName.value = host
                    LinkState.pairedIp.value = ip
                    LinkState.pairedPort.value = port
                    LinkState.pairedFingerprint.value = fingerprint
                    LinkState.laptopLocked.value = obj.optBoolean("laptopLocked", false)
                    LinkState.watchConnected.value = obj.optBoolean("watchConnected", false)
                    val btAddr = obj.optString("btAddress").trim()
                    if (btAddr.isNotEmpty()) {
                        LinkState.laptopBtAddress.value = btAddr
                        LinkState.laptopBtName.value = host
                    }
                    LinkState.statusText.value = "Connected to $host"
                    updateNotification("Connected to $host")
                    sendPacket(
                        PhoneHelpers.readTelemetry(this)
                            .put("biometricEnrolled", isBiometricEnrolledForHost(host, fingerprint))
                    )
                    sendPacket(
                        JSONObject()
                            .put("type", "contacts.list_resp")
                            .put("contacts", PhoneHelpers.readContactsSummary(this))
                    )
                    sendPacket(
                        JSONObject()
                            .put("type", "events.list_resp")
                            .put("events", PhoneHelpers.readCalendarEvents(this))
                    )
                    OmalexyWidgetUpdater.refreshAll(this)
                } else {
                    clearSavedTokenFor(ip, fingerprint)
                    LinkState.statusText.value = obj.optString("error", "Pairing failed — scan Pair QR once")
                    disconnectInternal(manual = true)
                }
            }
            "theme.palette" -> {
                LinkState.laptopTheme.value = obj
                OmalexyWidgetUpdater.refreshAll(this)
            }
            "auth.result" -> {
                LinkState.authPending.value = false
                if (obj.optBoolean("ok")) {
                    if (LinkState.pendingPasswordTrust.getAndSet(false)) {
                        val hostKey = LinkState.pairedFingerprint.value.ifBlank {
                            LinkState.pairedHostName.value.ifBlank { LinkState.savedHostHint.value.ifBlank { "default" } }
                        }
                        BiometricAuthHelper.markPasswordVerifiedForHost(this, hostKey)
                        LinkState.bioSessionTrusted.value = true
                    }
                    LinkState.authToken.value = obj.optString("authToken")
                    LinkState.unlockedUser.value = obj.optString("user")
                    LinkState.laptopLocked.value = obj.optBoolean("laptopLocked", false)
                    LinkState.watchConnected.value = obj.optBoolean("watchConnected", false)
                    LinkState.unlocked.value = true
                    LinkState.authError.value = ""
                    notifyBiometricEnrolledChanged()
                    sendPrivilegedPacket(JSONObject().put("type", "system.stats_req"))
                    sendPrivilegedPacket(JSONObject().put("type", "system.commands_req"))
                    sendPrivilegedPacket(JSONObject().put("type", "omarchy.menu_list").put("parent", "root"))
                    OmalexyWidgetUpdater.refreshAll(this)
                } else {
                    LinkState.unlocked.value = false
                    LinkState.authToken.value = ""
                    LinkState.pendingBioEnrollPassword.value = null
                    LinkState.pendingPasswordTrust.set(false)
                    LinkState.authError.value = obj.optString("error", "Incorrect laptop password")
                }
            }
            "auth.required", "auth.revoked" -> {
                LinkState.unlocked.value = false
                LinkState.authPending.value = false
                LinkState.authToken.value = ""
                LinkState.ptyOpen.value = false
                LinkState.liveScreenActive.value = false
        LinkState.watchConnected.value = false
        LinkState.watchScreenActive.value = false
        LinkState.watchScreenError.value = ""
                LinkState.authError.value = obj.optString("reason", "Locked")
            }
            "herdr.sessions_resp" -> {
                LinkState.herdrAvailable.value = obj.optBoolean("available", false)
                val arr = obj.optJSONArray("sessions") ?: JSONArray()
                val out = ArrayList<HerdrSessionInfo>(arr.length())
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val name = item.optString("name")
                    if (name.isNotBlank()) {
                        out.add(
                            HerdrSessionInfo(
                                name = name,
                                status = item.optString("status", "stopped"),
                                directory = item.optString("directory", ""),
                            )
                        )
                    }
                }
                LinkState.herdrSessions.value = out
            }
            "pty.opened" -> {
                val sid = obj.optString("sessionId")
                if (sid != "omarchy") {
                    LinkState.ptyOpen.value = true
                    if (obj.has("mode")) {
                        LinkState.ptyMode.value = obj.optString("mode", "shell")
                    }
                    if (obj.has("herdrSession")) {
                        val hs = obj.optString("herdrSession", "")
                        if (hs.isNotBlank()) LinkState.ptyHerdrSession.value = hs
                    }
                    if (obj.has("herdrAvailable")) {
                        LinkState.herdrAvailable.value = obj.optBoolean("herdrAvailable", false)
                    }
                }
            }
            "pty.exited" -> {
                val sid = obj.optString("sessionId")
                val code = obj.optInt("exitCode")
                if (sid == "omarchy") {
                    LinkState.appendOmarchyTerm("\n[Finished (exit $code)]\n")
                } else {
                    LinkState.ptyOpen.value = false
                    LinkState.feedTerminalBytes("\r\n[Session exited ($code)]\r\n".toByteArray(Charsets.UTF_8))
                }
            }
            "pty.output" -> {
                val sid = obj.optString("sessionId")
                val raw = Base64.decode(obj.optString("dataBase64"), Base64.DEFAULT)
                if (sid == "omarchy") {
                    LinkState.appendOmarchyTerm(String(raw, Charsets.UTF_8))
                } else {
                    LinkState.feedTerminalBytes(raw) { reply ->
                        val b64 = Base64.encodeToString(reply, Base64.NO_WRAP)
                        sendPrivilegedPacket(
                            JSONObject()
                                .put("type", "pty.input")
                                .put("sessionId", sid.ifBlank { "device" })
                                .put("dataBase64", b64)
                        )
                    }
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
                val locked = obj.optBoolean("laptopLocked", false)
                LinkState.laptopLocked.value = locked
                val media = obj.optJSONObject("media")
                media?.let { LinkState.mediaState.value = it }
                if (obj.has("midiAvailable")) {
                    LinkState.midiAvailable.value = obj.optBoolean("midiAvailable", false)
                }
                val sig = "$locked|${media?.optString("status")}|${media?.optString("title")}|${media?.optString("artist")}"
                val now = android.os.SystemClock.elapsedRealtime()
                if (sig != lastWidgetSig || now - lastWidgetRefreshMs >= 15_000L) {
                    lastWidgetSig = sig
                    lastWidgetRefreshMs = now
                    OmalexyWidgetUpdater.refreshAll(this)
                }
            }
            "media.state" -> {
                LinkState.mediaState.value = obj
                val sig = "${LinkState.laptopLocked.value}|${obj.optString("status")}|${obj.optString("title")}|${obj.optString("artist")}"
                val now = android.os.SystemClock.elapsedRealtime()
                if (sig != lastWidgetSig || now - lastWidgetRefreshMs >= 15_000L) {
                    lastWidgetSig = sig
                    lastWidgetRefreshMs = now
                    OmalexyWidgetUpdater.refreshAll(this)
                }
            }
            "clipboard.history_resp" -> {
                val arr = obj.optJSONArray("items") ?: JSONArray()
                val out = ArrayList<String>(arr.length())
                for (i in 0 until arr.length()) {
                    val s = arr.optString(i)
                    if (s.isNotBlank()) out.add(s)
                }
                LinkState.clipboardHistory.value = out
            }
            "screen.status" -> {
                LinkState.liveScreenActive.value = obj.optBoolean("active", false)
                LinkState.liveScreenError.value = obj.optString("error", "")
            }
            "watch.status" -> {
                val conn = obj.optBoolean("connected", false)
                LinkState.watchConnected.value = conn
                LinkState.watchName.value = obj.optString("name", "")
                LinkState.watchBattery.value = obj.optInt("battery", -1)
                LinkState.watchBridgeEnabled.value = obj.optBoolean("bridgeEnabled", true)
                if (!conn) {
                    LinkState.watchScreenActive.value = false
                    LinkState.watchScreenError.value = ""
                }
            }
            "watch.screen_status" -> {
                LinkState.watchScreenActive.value = obj.optBoolean("active", false)
                LinkState.watchScreenError.value = obj.optString("error", "")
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
                        clipboardManager?.setPrimaryClip(ClipData.newPlainText("Omalexy", text))
                    }
                }
            }
            "clipboard.image" -> {
                val b64 = obj.optString("dataBase64")
                val hash = obj.optString("hash")
                if (b64.isNotEmpty() && hash != lastClipImageHash) {
                    try {
                        val bytes = Base64.decode(b64, Base64.DEFAULT)
                        if (bytes.isNotEmpty()) {
                            lastClipImageHash = hash.ifEmpty {
                                MessageDigest.getInstance("SHA-256").digest(bytes)
                                    .joinToString("") { "%02x".format(it) }
                            }
                            val clipDir = File(cacheDir, "clipboard").apply { mkdirs() }
                            val file = File(clipDir, "clipboard_latest.png")
                            FileOutputStream(file).use { it.write(bytes) }
                            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
                            suppressNextClipboard = true
                            Handler(mainLooper).post {
                                clipboardManager?.setPrimaryClip(ClipData.newUri(contentResolver, "Omalexy", uri))
                            }
                        }
                    } catch (_: Exception) {
                    }
                }
            }
            "dnd.sync" -> {
                PhoneHelpers.setPhoneDnd(this, obj.optBoolean("enabled", false))
            }
            "audio.mic_control" -> {
                if (obj.optBoolean("active", false)) {
                    startWifiMic(obj.optInt("sampleRate", 48000), obj.optInt("channels", 1))
                } else {
                    stopWifiMic()
                }
            }
            "share.url" -> {
                val url = obj.optString("url")
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    val i = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(i)
                }
            }
            "handoff.laptop_tab" -> {
                val url = obj.optString("url").trim()
                val title = obj.optString("title").trim()
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    LinkState.laptopHandoffUrl.value = url
                    LinkState.laptopHandoffTitle.value = title
                }
            }
            "auth.biometric_prompt" -> {
                val host = obj.optString("host", LinkState.pairedHostName.value.ifBlank { "Omarchy" })
                val nonce = obj.optString("nonce", "")
                val purpose = obj.optString("purpose", "unlock")
                val command = obj.optString("command", "")
                val isCmdApproval = (purpose == "sudo" || purpose == "voice_agent")
                LinkState.pendingAuthNonce.value = nonce
                LinkState.pendingAuthPurpose.value = purpose
                LinkState.pendingAuthCommand.value = command
                if (purpose == "unlock") LinkState.laptopLocked.value = true
                LinkState.biometricUnlockPromptSeq.value = System.currentTimeMillis()
                val unlockIntent = Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    putExtra(EXTRA_TRIGGER_BIO, true)
                }
                val pi = PendingIntent.getActivity(
                    this, 2002, unlockIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val denyIntent = Intent(this, LinkService::class.java).apply { action = ACTION_DENY_BIO }
                val denyPi = PendingIntent.getService(
                    this, 2009, denyIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val notifTitle = if (isCmdApproval) "Approve $host Command" else "Unlock $host Laptop"
                val notifBody = if (isCmdApproval && command.isNotBlank()) {
                    "Tap to approve with fingerprint: $command"
                } else {
                    "Tap to scan fingerprint and unlock your laptop screen"
                }
                val notif = NotificationCompat.Builder(this, CHANNEL_BIO_ID)
                    .setSmallIcon(R.drawable.ic_omalexy_mark)
                    .setContentTitle(notifTitle)
                    .setContentText(notifBody)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(notifBody))
                    .setCategory(NotificationCompat.CATEGORY_CALL)
                    .setPriority(NotificationCompat.PRIORITY_MAX)
                    .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                    .setDefaults(NotificationCompat.DEFAULT_ALL)
                    .setVibrate(longArrayOf(0L, 180L, 90L, 180L))
                    .setFullScreenIntent(pi, true)
                    .setTimeoutAfter(90000L)
                    .setAutoCancel(true)
                    .setContentIntent(pi)
                    .addAction(0, "Approve", pi)
                    .addAction(0, "Deny", denyPi)
                    .build()
                try {
                    val nm = getSystemService(NotificationManager::class.java)
                    nm.notify(BIO_NOTIF_ID, notif)
                } catch (_: Exception) {
                }
                if (isCmdApproval) {
                    try {
                        startActivity(unlockIntent)
                    } catch (_: Exception) {
                    }
                }
            }
            "laptop.notification" -> {
                val app = obj.optString("app", "Omarchy")
                val title = obj.optString("title", "").ifBlank { app }
                val body = obj.optString("body", "")
                val key = obj.optString("key", "${app}:${title}:${System.currentTimeMillis()}")
                val openPi = PendingIntent.getActivity(
                    this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
                )
                val notif = NotificationCompat.Builder(this, CHANNEL_LAPTOP_ID)
                    .setSmallIcon(R.drawable.ic_omalexy_mark)
                    .setContentTitle(if (title == app) app else "$app · $title")
                    .setContentText(body.ifBlank { title })
                    .setStyle(NotificationCompat.BigTextStyle().bigText(body.ifBlank { title }))
                    .setAutoCancel(true)
                    .setContentIntent(openPi)
                    .build()
                try {
                    val nm = getSystemService(NotificationManager::class.java)
                    val nid = 3000 + ((key.hashCode() and 0x7FFFFFFF) % 4000)
                    nm.notify(nid, notif)
                } catch (_: Exception) {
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
                if (id.isBlank()) return
                val existing = incomingFiles.remove(id)
                if (existing != null) {
                    try { existing.first.close() } catch (_: Exception) {}
                }
                if (incomingFiles.size >= 8) {
                    sendBulkPacket(JSONObject().put("type", "file.cancel").put("id", id))
                    return
                }
                val name = obj.optString("name", "transfer.bin")
                val (stream, savedDesc) = PhoneHelpers.createDownloadOutputStream(this, name)
                if (stream != null) {
                    incomingFiles[id] = Pair(BufferedOutputStream(stream, 32 * 1024), savedDesc)
                }
            }
            "file.chunk" -> {
                val id = obj.optString("id")
                val entry = incomingFiles[id] ?: return
                try {
                    val bytes = Base64.decode(obj.optString("dataBase64"), Base64.DEFAULT)
                    entry.first.write(bytes)
                } catch (_: Exception) {
                    incomingFiles.remove(id)?.let {
                        try { it.first.close() } catch (_: Exception) {}
                    }
                    sendBulkPacket(JSONObject().put("type", "file.cancel").put("id", id))
                }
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
            "file.cancel" -> {
                val id = obj.optString("id")
                incomingFiles.remove(id)?.let {
                    try { it.first.close() } catch (_: Exception) {}
                }
            }
            "fs.list" -> {
                val reqId = obj.optString("reqId")
                val path = obj.optString("path", "/sdcard")
                if (PhoneHelpers.isFilePasswordEnabled(this) && !LinkState.fileAccessUnlocked.value) {
                    sendPacket(
                        JSONObject()
                            .put("type", "fs.locked")
                            .put("reqId", reqId)
                            .put("locked", true)
                            .put("path", path)
                            .put("error", "Phone file password required")
                    )
                    return
                }
                val (ok, entries) = PhoneHelpers.listDirectoryChecked(path)
                val resp = JSONObject()
                    .put("type", "fs.list_resp")
                    .put("reqId", reqId)
                    .put("ok", ok)
                    .put("path", path)
                    .put("entries", entries)
                if (!ok) resp.put("error", "Permission denied")
                sendPacket(resp)
            }
            "fs.stat" -> {
                val reqId = obj.optString("reqId")
                val path = obj.optString("path", "/sdcard")
                if (PhoneHelpers.isFilePasswordEnabled(this) && !LinkState.fileAccessUnlocked.value) {
                    sendPacket(JSONObject().put("type", "fs.locked").put("reqId", reqId).put("locked", true))
                    return
                }
                val resp = PhoneHelpers.statPath(path).put("type", "fs.stat_resp").put("reqId", reqId)
                sendPacket(resp)
            }
            "fs.read" -> {
                val reqId = obj.optString("reqId")
                val path = obj.optString("path")
                if (PhoneHelpers.isFilePasswordEnabled(this) && !LinkState.fileAccessUnlocked.value) {
                    sendPacket(JSONObject().put("type", "fs.locked").put("reqId", reqId).put("locked", true))
                    return
                }
                val offset = obj.optLong("offset", 0L)
                val length = obj.optInt("length", 128 * 1024)
                sendBulkPacket(PhoneHelpers.readFileRange(path, offset, length).put("type", "fs.read_resp").put("reqId", reqId))
            }
            "fs.write" -> {
                val reqId = obj.optString("reqId")
                val path = obj.optString("path")
                if (PhoneHelpers.isFilePasswordEnabled(this) && !LinkState.fileAccessUnlocked.value) {
                    sendPacket(JSONObject().put("type", "fs.locked").put("reqId", reqId).put("locked", true))
                    return
                }
                val offset = obj.optLong("offset", 0L)
                val data = Base64.decode(obj.optString("dataBase64"), Base64.DEFAULT)
                val create = obj.optBoolean("create", false)
                val truncate = obj.optBoolean("truncate", false)
                sendPacket(
                    PhoneHelpers.writeFileRange(path, offset, data, create, truncate)
                        .put("type", "fs.write_resp")
                        .put("reqId", reqId)
                )
            }
            "fs.mkdir" -> {
                val reqId = obj.optString("reqId")
                if (PhoneHelpers.isFilePasswordEnabled(this) && !LinkState.fileAccessUnlocked.value) {
                    sendPacket(JSONObject().put("type", "fs.locked").put("reqId", reqId).put("locked", true))
                    return
                }
                sendPacket(PhoneHelpers.mkdirPath(obj.optString("path")).put("type", "fs.op_resp").put("reqId", reqId))
            }
            "fs.unlink" -> {
                val reqId = obj.optString("reqId")
                if (PhoneHelpers.isFilePasswordEnabled(this) && !LinkState.fileAccessUnlocked.value) {
                    sendPacket(JSONObject().put("type", "fs.locked").put("reqId", reqId).put("locked", true))
                    return
                }
                sendPacket(PhoneHelpers.unlinkPath(obj.optString("path")).put("type", "fs.op_resp").put("reqId", reqId))
            }
            "fs.rmdir" -> {
                val reqId = obj.optString("reqId")
                if (PhoneHelpers.isFilePasswordEnabled(this) && !LinkState.fileAccessUnlocked.value) {
                    sendPacket(JSONObject().put("type", "fs.locked").put("reqId", reqId).put("locked", true))
                    return
                }
                sendPacket(PhoneHelpers.rmdirPath(obj.optString("path")).put("type", "fs.op_resp").put("reqId", reqId))
            }
            "fs.rename" -> {
                val reqId = obj.optString("reqId")
                if (PhoneHelpers.isFilePasswordEnabled(this) && !LinkState.fileAccessUnlocked.value) {
                    sendPacket(JSONObject().put("type", "fs.locked").put("reqId", reqId).put("locked", true))
                    return
                }
                sendPacket(
                    PhoneHelpers.renamePath(obj.optString("from"), obj.optString("to"))
                        .put("type", "fs.op_resp")
                        .put("reqId", reqId)
                )
            }
            "fs.truncate" -> {
                val reqId = obj.optString("reqId")
                if (PhoneHelpers.isFilePasswordEnabled(this) && !LinkState.fileAccessUnlocked.value) {
                    sendPacket(JSONObject().put("type", "fs.locked").put("reqId", reqId).put("locked", true))
                    return
                }
                sendPacket(
                    PhoneHelpers.truncatePath(obj.optString("path"), obj.optLong("size", 0L))
                        .put("type", "fs.op_resp")
                        .put("reqId", reqId)
                )
            }
            "fs.unlock" -> {
                val waitSec = checkUnlockBackoff(isCamera = false)
                if (waitSec > 0L) {
                    sendPacket(
                        JSONObject()
                            .put("type", "fs.unlock_resp")
                            .put("ok", false)
                            .put("error", "Too many failed attempts — wait ${waitSec}s")
                    )
                    return
                }
                val pw = obj.optString("password")
                val path = obj.optString("path", "/sdcard")
                if (!PhoneHelpers.isFilePasswordEnabled(this) || PhoneHelpers.verifyFilePassword(this, pw)) {
                    resetUnlockFailures(isCamera = false)
                    LinkState.fileAccessUnlocked.value = true
                    sendPacket(JSONObject().put("type", "fs.unlock_resp").put("ok", true))
                    val (ok, entries) = PhoneHelpers.listDirectoryChecked(path)
                    val listResp = JSONObject()
                        .put("type", "fs.list_resp")
                        .put("ok", ok)
                        .put("path", path)
                        .put("entries", entries)
                    if (!ok) listResp.put("error", "Permission denied")
                    sendPacket(listResp)
                } else {
                    val lockedSec = recordUnlockFailure(isCamera = false)
                    val msg = if (lockedSec > 0L) "Too many failed attempts — locked for ${lockedSec}s"
                    else "Incorrect phone file password"
                    sendPacket(
                        JSONObject()
                            .put("type", "fs.unlock_resp")
                            .put("ok", false)
                            .put("error", msg)
                    )
                }
            }
            "fs.lock" -> {
                LinkState.fileAccessUnlocked.value = false
                PhoneHelpers.closeCachedFiles()
                sendPacket(
                    JSONObject()
                        .put("type", "fs.locked")
                        .put("locked", true)
                        .put("error", "Device files locked")
                )
            }
            "fs.download" -> {
                if (PhoneHelpers.isFilePasswordEnabled(this) && !LinkState.fileAccessUnlocked.value) {
                    sendPacket(
                        JSONObject()
                            .put("type", "fs.locked")
                            .put("locked", true)
                            .put("error", "Phone file password required")
                    )
                    return
                }
                val path = obj.optString("path")
                val f = PhoneHelpers.sanitizeSdcardFile(path)
                if (f != null && f.exists() && f.isFile) {
                    Thread {
                        sendStreamFile(f.name, f.length()) { java.io.FileInputStream(f) }
                    }.start()
                }
            }
            "notification.reply" -> {
                OmalexyNotificationListener.reply(obj.optString("key"), obj.optString("text"))
            }
            "sms.threads" -> {
                sendBulkPacket(
                    JSONObject()
                        .put("type", "sms.threads_resp")
                        .put("threads", PhoneHelpers.readSmsThreads(this))
                )
            }
            "sms.messages" -> {
                val tid = obj.optString("threadId")
                sendBulkPacket(
                    JSONObject()
                        .put("type", "sms.messages_resp")
                        .put("threadId", tid)
                        .put("messages", PhoneHelpers.readSmsMessages(this, tid))
                )
            }
            "sms.send" -> {
                PhoneHelpers.sendSms(this, obj.optString("address"), obj.optString("body"))
            }
            "events.list" -> {
                sendBulkPacket(
                    JSONObject()
                        .put("type", "events.list_resp")
                        .put("events", PhoneHelpers.readCalendarEvents(this))
                )
            }
            "camera.stream" -> {
                val active = obj.optBoolean("active")
                val facing = obj.optString("facing", "back")
                if (!active) {
                    stopCameraStream()
                } else if (LinkState.cameraAccessUnlocked.value) {
                    startCameraStream(facing)
                } else {
                    LinkState.pendingCameraFacing.value = facing
                    sendPacket(
                        JSONObject()
                            .put("type", "camera.locked")
                            .put("locked", true)
                            .put("hasPassword", PhoneHelpers.isFilePasswordEnabled(this))
                            .put("error", "Verify with phone fingerprint/PIN or enter phone password")
                    )
                    promptCameraApprovalOnPhone(facing)
                }
            }
            "camera.unlock" -> {
                val waitSec = checkUnlockBackoff(isCamera = true)
                if (waitSec > 0L) {
                    sendPacket(
                        JSONObject()
                            .put("type", "camera.unlock_resp")
                            .put("ok", false)
                            .put("hasPassword", PhoneHelpers.isFilePasswordEnabled(this))
                            .put("error", "Too many failed attempts — wait ${waitSec}s")
                    )
                    return
                }
                val pw = obj.optString("password")
                val facing = obj.optString("facing", LinkState.pendingCameraFacing.value)
                if (PhoneHelpers.isFilePasswordEnabled(this) && PhoneHelpers.verifyFilePassword(this, pw)) {
                    resetUnlockFailures(isCamera = true)
                    LinkState.cameraAccessUnlocked.value = true
                    sendPacket(JSONObject().put("type", "camera.unlock_resp").put("ok", true))
                    startCameraStream(facing)
                } else {
                    val lockedSec = if (PhoneHelpers.isFilePasswordEnabled(this)) recordUnlockFailure(isCamera = true) else 0L
                    sendPacket(
                        JSONObject()
                            .put("type", "camera.unlock_resp")
                            .put("ok", false)
                            .put("hasPassword", PhoneHelpers.isFilePasswordEnabled(this))
                            .put(
                                "error",
                                when {
                                    lockedSec > 0L -> "Too many failed attempts — locked for ${lockedSec}s"
                                    PhoneHelpers.isFilePasswordEnabled(this) -> "Incorrect phone password"
                                    else -> "No phone password set — approve with fingerprint on phone"
                                }
                            )
                    )
                }
            }
            "camera.lock" -> {
                LinkState.cameraAccessUnlocked.value = false
                stopCameraStream()
                sendPacket(
                    JSONObject()
                        .put("type", "camera.locked")
                        .put("locked", true)
                        .put("hasPassword", PhoneHelpers.isFilePasswordEnabled(this))
                        .put("error", "Phone camera locked")
                )
            }
            "call.action" -> {
                val action = obj.optString("action").lowercase()
                when (action) {
                    "answer" -> {
                        val (ok, msg) = PhoneHelpers.answerIncomingCall(this)
                        if (!ok) {
                            notifyPermissionActionNeeded("Allow Call Answering", msg)
                        }
                        sendPacket(
                            JSONObject()
                                .put("type", "call.action_result")
                                .put("action", action)
                                .put("ok", ok)
                                .put("message", msg)
                        )
                    }
                    "decline", "end" -> {
                        val (ok, msg) = PhoneHelpers.endOrDeclineCall(this)
                        sendPacket(
                            JSONObject()
                                .put("type", "call.action_result")
                                .put("action", action)
                                .put("ok", ok)
                                .put("message", msg)
                        )
                    }
                    "mute" -> {
                        val muted = PhoneHelpers.toggleCallMute(this)
                        sendPacket(
                            JSONObject()
                                .put("type", "call.action_result")
                                .put("action", action)
                                .put("ok", true)
                                .put("muted", muted)
                                .put("message", if (muted) "Phone mic muted" else "Phone mic unmuted")
                        )
                    }
                    "speaker" -> {
                        val speaker = PhoneHelpers.toggleCallSpeaker(this)
                        sendPacket(
                            JSONObject()
                                .put("type", "call.action_result")
                                .put("action", action)
                                .put("ok", true)
                                .put("speaker", speaker)
                                .put("message", if (speaker) "Phone speaker ON" else "Phone speaker OFF")
                        )
                    }
                    "to_phone" -> {
                        PhoneHelpers.transferCallAudioToPhone(this)
                        sendPacket(
                            JSONObject()
                                .put("type", "call.action_result")
                                .put("action", action)
                                .put("ok", true)
                                .put("message", "Call audio moved to phone")
                        )
                    }
                    "to_laptop" -> {
                        PhoneHelpers.routeCallAudioToBluetoothIfAvailable(this)
                        sendPacket(
                            JSONObject()
                                .put("type", "call.action_result")
                                .put("action", action)
                                .put("ok", true)
                                .put("message", "Call audio moved to laptop")
                        )
                    }
                }
            }
            "call.dial" -> {
                val number = obj.optString("number").trim()
                val (ok, msg) = PhoneHelpers.placeOutgoingCall(this, number)
                if (!ok) {
                    notifyPermissionActionNeeded("Allow Making Phone Calls", msg)
                }
                sendPacket(
                    JSONObject()
                        .put("type", "call.action_result")
                        .put("action", "dial")
                        .put("ok", ok)
                        .put("message", msg)
                )
            }
            "contacts.list" -> {
                sendBulkPacket(
                    JSONObject()
                        .put("type", "contacts.list_resp")
                        .put("contacts", PhoneHelpers.readContactsSummary(this))
                )
            }
            "bt.pair_hint" -> {
                val addr = obj.optString("address").trim()
                val name = obj.optString("name", "Omarchy").trim().ifEmpty { "Omarchy" }
                LinkState.laptopBtAddress.value = addr
                LinkState.laptopBtName.value = name
                if (addr.isNotEmpty() && !PhoneHelpers.isBluetoothBonded(this, addr)) {
                    val (ok, msg) = PhoneHelpers.startBluetoothBond(this, addr)
                    if (!ok) {
                        val btIntent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                        }
                        val pi = PendingIntent.getActivity(
                            this, 2004, btIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                        )
                        val notif = NotificationCompat.Builder(this, CHANNEL_BIO_ID)
                            .setSmallIcon(R.drawable.ic_omalexy_mark)
                            .setContentTitle("Pair Bluetooth with $name")
                            .setContentText("Tap to pair Bluetooth so calls play on your laptop ($msg)")
                            .setPriority(NotificationCompat.PRIORITY_HIGH)
                            .setAutoCancel(true)
                            .setContentIntent(pi)
                            .build()
                        try {
                            getSystemService(NotificationManager::class.java).notify(1004, notif)
                        } catch (_: Exception) {
                        }
                    }
                }
            }
        }
    }

    private fun notifyPermissionActionNeeded(title: String, body: String) {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pi = PendingIntent.getActivity(
            this, 2003, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(this, CHANNEL_BIO_ID)
            .setSmallIcon(R.drawable.ic_omalexy_mark)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        try {
            getSystemService(NotificationManager::class.java).notify(1003, notif)
        } catch (_: Exception) {
        }
    }

    private fun promptCameraApprovalOnPhone(facing: String) {
        LinkState.pendingCameraFacing.value = facing
        LinkState.cameraApprovalSeq.value = System.currentTimeMillis()
        val host = LinkState.pairedHostName.value.ifBlank { "Omarchy" }
        val approveIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_APPROVE_CAMERA, true)
        }
        val pi = PendingIntent.getActivity(
            this, 2005, approveIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(this, CHANNEL_BIO_ID)
            .setSmallIcon(R.drawable.ic_omalexy_mark)
            .setContentTitle("Allow $host Webcam Access")
            .setContentText("Tap to verify with fingerprint or PIN to stream your camera")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        try {
            getSystemService(NotificationManager::class.java).notify(1005, notif)
        } catch (_: Exception) {
        }
    }

    fun approveCameraFromPhone() {
        LinkState.cameraAccessUnlocked.value = true
        sendPacket(JSONObject().put("type", "camera.unlock_resp").put("ok", true))
        startCameraStream(LinkState.pendingCameraFacing.value)
        try {
            getSystemService(NotificationManager::class.java).cancel(1005)
        } catch (_: Exception) {
        }
    }

    fun notifyCameraApprovalDenied(reason: String) {
        sendPacket(
            JSONObject()
                .put("type", "camera.unlock_resp")
                .put("ok", false)
                .put("hasPassword", PhoneHelpers.isFilePasswordEnabled(this))
                .put("error", reason)
        )
    }

    @SuppressLint("MissingPermission")
    private fun startCameraStream(facing: String) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            return
        }
        stopCameraStream()
        val myGen = cameraGen.incrementAndGet()
        val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val targetFacing = if (facing == "front") CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
        val camId = cm.cameraIdList.firstOrNull { id ->
            cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == targetFacing
        } ?: cm.cameraIdList.firstOrNull() ?: return

        val thread = HandlerThread("OmalexyCam").also { it.start() }
        camThread = thread
        val handler = Handler(thread.looper)

        val reader = ImageReader.newInstance(640, 480, ImageFormat.JPEG, 2)
        imageReader = reader
        reader.setOnImageAvailableListener({ r ->
            val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                if (cameraGen.get() != myGen) return@setOnImageAvailableListener
                val now = System.currentTimeMillis()
                if (now - lastFrameSentMs >= 100) {
                    lastFrameSentMs = now
                    val buf = img.planes[0].buffer
                    val bytes = ByteArray(buf.remaining())
                    buf.get(bytes)
                    val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                    sendCameraFrame(JSONObject().put("type", "camera.frame").put("jpegBase64", b64))
                }
            } finally {
                img.close()
            }
        }, handler)

        val targetChars = cm.getCameraCharacteristics(camId)
        val fpsRanges = targetChars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
        val preferredFps = fpsRanges?.filter { it.upper <= 15 && it.lower <= 15 }
            ?.maxByOrNull { it.upper * 100 + it.lower }
            ?: fpsRanges?.minByOrNull { it.upper }

        cm.openCamera(camId, object : CameraDevice.StateCallback() {
            override fun onOpened(device: CameraDevice) {
                if (cameraGen.get() != myGen) {
                    device.close()
                    return
                }
                cameraDevice = device
                try {
                    val req = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                        addTarget(reader.surface)
                        preferredFps?.let { set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
                        set(CaptureRequest.JPEG_QUALITY, 65.toByte())
                    }
                    @Suppress("DEPRECATION")
                    device.createCaptureSession(listOf(reader.surface), object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(session: CameraCaptureSession) {
                            if (cameraGen.get() != myGen) {
                                session.close()
                                device.close()
                                return
                            }
                            cameraSession = session
                            try {
                                session.setRepeatingRequest(req.build(), null, handler)
                            } catch (_: Exception) {
                            }
                        }
                        override fun onConfigureFailed(session: CameraCaptureSession) {
                            session.close()
                        }
                    }, handler)
                } catch (_: Exception) {
                    if (cameraGen.get() != myGen) device.close()
                }
            }
            override fun onDisconnected(device: CameraDevice) {
                if (cameraDevice === device) cameraDevice = null
                device.close()
            }
            override fun onError(device: CameraDevice, error: Int) {
                if (cameraDevice === device) cameraDevice = null
                device.close()
            }
        }, handler)
    }

    private fun stopCameraStream() {
        cameraGen.incrementAndGet()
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

    @SuppressLint("MissingPermission")
    private fun startWifiMic(sampleRate: Int, channels: Int) {
        synchronized(wifiMicLock) {
            if (wifiMicRunning) return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            sendPacket(
                JSONObject()
                    .put("type", "audio.mic_state")
                    .put("active", false)
                    .put("error", "Grant Microphone permission in Omalexy app on phone")
            )
            notifyPermissionActionNeeded("Allow Microphone", "Grant Microphone access in Omalexy to use Wi-Fi Mic")
            return
        }
        val chCfg = if (channels == 2) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
        val rate = sampleRate.coerceIn(16000, 48000)
        val minBuf = AudioRecord.getMinBufferSize(rate, chCfg, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) {
            sendPacket(JSONObject().put("type", "audio.mic_state").put("active", false).put("error", "AudioRecord unavailable"))
            return
        }
        val frameBytes = (rate / 50) * channels * 2 // 20ms PCM
        val rec = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            rate,
            chCfg,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuf, frameBytes * 4)
        )
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            sendPacket(JSONObject().put("type", "audio.mic_state").put("active", false).put("error", "Mic init failed"))
            return
        }
        val myGen: Long
        synchronized(wifiMicLock) {
            if (wifiMicRunning) {
                rec.release()
                return
            }
            myGen = wifiMicGen.incrementAndGet()
            audioRecord = rec
            wifiMicRunning = true
            LinkState.wifiMicActive.value = true
            sendPacket(JSONObject().put("type", "audio.mic_state").put("active", true))
            rec.startRecording()

            wifiMicThread = Thread {
                val buf = ByteArray(frameBytes)
                while (wifiMicRunning && wifiMicGen.get() == myGen && LinkState.connected.value) {
                    val n = try { rec.read(buf, 0, buf.size) } catch (_: Exception) { -1 }
                    if (n > 0) {
                        val slice = if (n == buf.size) buf else buf.copyOf(n)
                        sendMicFrame(
                            JSONObject()
                                .put("type", "audio.mic_frame")
                                .put("sampleRate", rate)
                                .put("channels", channels)
                                .put("dataBase64", Base64.encodeToString(slice, Base64.NO_WRAP))
                        )
                    } else if (n < 0) {
                        break
                    }
                }
                stopWifiMic(expectedGen = myGen)
            }.apply { start() }
        }
    }

    private fun stopWifiMic(expectedGen: Long? = null) {
        val wasRunning: Boolean
        val rec: AudioRecord?
        synchronized(wifiMicLock) {
            if (expectedGen != null && wifiMicGen.get() != expectedGen) return
            wifiMicGen.incrementAndGet()
            wasRunning = wifiMicRunning
            wifiMicRunning = false
            rec = audioRecord
            audioRecord = null
            wifiMicThread = null
        }
        LinkState.wifiMicActive.value = false
        try {
            rec?.stop()
        } catch (_: Exception) {
        }
        try {
            rec?.release()
        } catch (_: Exception) {
        }
        if (wasRunning && LinkState.connected.value) {
            sendPacket(JSONObject().put("type", "audio.mic_state").put("active", false))
        }
    }
}
