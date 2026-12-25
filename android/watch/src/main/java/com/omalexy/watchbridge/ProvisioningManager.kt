package com.omalexy.watchbridge

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.os.ParcelUuid
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Enables zero-ADB setup on new Wi-Fi networks or new Omalexy laptops via:
 * 1. Local Web Setup portal on http://<watch-ip>:45925/ (requires ephemeral on-screen PIN, disabled once paired)
 * 2. Encrypted+MITM BLE GATT provisioning service ("Omalexy-Watch", UUID 0000FE55-...)
 */
class ProvisioningManager(
    private val context: Context,
    private val onProvisionRequest: (ssid: String, psk: String, ip: String, code: String, pw: String) -> Unit,
    private val onDiscoverRequest: () -> Unit,
    private val isAlreadyPaired: () -> Boolean = { WatchState.connected },
) {
    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("0000FE55-0000-1000-8000-00805F9B34FB")
        val CHAR_WRITE_UUID: UUID = UUID.fromString("0000FE56-0000-1000-8000-00805F9B34FB")
        val CHAR_STATUS_UUID: UUID = UUID.fromString("0000FE57-0000-1000-8000-00805F9B34FB")
        const val HTTP_PORT = 45925
        private const val MAX_BLE_WRITE_BYTES = 4096
        private const val MAX_HTTP_BODY_BYTES = 8192
    }

    @Volatile private var running = false
    @Volatile var setupPin: String = ""
        private set
    private var httpSocket: ServerSocket? = null
    private var httpPool: ExecutorService? = null
    private var gattServer: BluetoothGattServer? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private val bleWriteBuffers = ConcurrentHashMap<String, ByteArrayOutputStream>()
    private val pinLock = Any()
    private var pinFailures = 0
    private var pinLockedUntilMs = 0L

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {}
        override fun onStartFailure(errorCode: Int) {}
    }

    fun start() {
        if (running) return
        running = true
        val pinNum = SecureRandom().nextInt(900000) + 100000
        setupPin = pinNum.toString()
        WatchState.setupPin = setupPin
        WatchState.notifyChanged()
        startHttpServer()
        startBleGattServer()
    }

    fun stop() {
        running = false
        setupPin = ""
        WatchState.setupPin = ""
        try { httpSocket?.close() } catch (_: Exception) {}
        httpSocket = null
        httpPool?.shutdownNow()
        httpPool = null
        stopBleGattServer()
    }

    private fun rotatePinLocked() {
        val pinNum = SecureRandom().nextInt(900000) + 100000
        setupPin = pinNum.toString()
        WatchState.setupPin = setupPin
        WatchState.notifyChanged()
    }

    private fun verifyPin(candidate: String): Boolean = synchronized(pinLock) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (pinLockedUntilMs > now) return false
        val expected = setupPin
        if (expected.isEmpty() || candidate.isEmpty()) return false
        val ok = MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            candidate.trim().toByteArray(Charsets.UTF_8)
        )
        if (ok) {
            pinFailures = 0
            pinLockedUntilMs = 0L
        } else {
            pinFailures++
            if (pinFailures >= 5) {
                pinFailures = 0
                pinLockedUntilMs = now + 30_000L
                rotatePinLocked()
            }
        }
        ok
    }

    fun localIpAddress(): String {
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                for (ia in iface.interfaceAddresses) {
                    val addr = ia.address
                    if (addr is Inet4Address) return addr.hostAddress.orEmpty()
                }
            }
        } catch (_: Exception) {}
        return ""
    }

    @Suppress("DEPRECATION")
    fun connectWifi(ssid: String, password: String): Boolean {
        val cleanSsid = ssid.trim()
        if (cleanSsid.isEmpty() || cleanSsid.length > 32) return false
        if (cleanSsid.any { it.code < 0x20 || it.code == 0x7f || it == '"' || it == '\\' }) return false
        if (password.isNotEmpty() && password.length !in 8..64) return false
        if (password.any { it.code < 0x20 || it.code == 0x7f }) return false
        return try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            if (!wm.isWifiEnabled) wm.isWifiEnabled = true
            val isHexPsk = password.length == 64 && password.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
            val cfg = WifiConfiguration().apply {
                SSID = "\"$cleanSsid\""
                if (password.isEmpty()) {
                    allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE)
                } else if (isHexPsk) {
                    preSharedKey = password
                } else {
                    if (password.any { it == '"' || it == '\\' }) return false
                    preSharedKey = "\"$password\""
                }
            }
            val existing = wm.configuredNetworks?.firstOrNull { it.SSID == cfg.SSID }
            val netId = if (existing != null) {
                wm.updateNetwork(cfg.apply { networkId = existing.networkId }).let {
                    if (it >= 0) it else existing.networkId
                }
            } else {
                wm.addNetwork(cfg)
            }
            if (netId < 0) return false
            wm.disconnect()
            val enabled = wm.enableNetwork(netId, true)
            val saved = wm.saveConfiguration()
            val reconnected = wm.reconnect()
            enabled && saved && reconnected
        } catch (_: Exception) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun startBleGattServer() {
        try {
            val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
            val adapter: BluetoothAdapter = bm.adapter ?: return
            if (!adapter.isEnabled) return

            gattServer = bm.openGattServer(context, object : BluetoothGattServerCallback() {
                override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
                    if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                        bleWriteBuffers.remove(device.address)
                    }
                }

                override fun onCharacteristicReadRequest(
                    device: BluetoothDevice,
                    requestId: Int,
                    offset: Int,
                    characteristic: BluetoothGattCharacteristic
                ) {
                    if (offset < 0) {
                        gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_INVALID_OFFSET, 0, null)
                        return
                    }
                    if (characteristic.uuid == CHAR_STATUS_UUID) {
                        val status = JSONObject()
                            .put("connected", WatchState.connected)
                            .put("unlocked", WatchState.unlocked)
                            .put("host", WatchState.hostName)
                            .put("ip", localIpAddress())
                            .put("discoveredIp", WatchState.discoveredIp)
                            .toString()
                            .toByteArray(Charsets.UTF_8)
                        val slice = if (offset <= status.size) status.copyOfRange(offset, status.size) else ByteArray(0)
                        gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, slice)
                    } else {
                        gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_FAILURE, 0, null)
                    }
                }

                override fun onCharacteristicWriteRequest(
                    device: BluetoothDevice,
                    requestId: Int,
                    characteristic: BluetoothGattCharacteristic,
                    preparedWrite: Boolean,
                    responseNeeded: Boolean,
                    offset: Int,
                    value: ByteArray?
                ) {
                    if (offset < 0 || characteristic.uuid != CHAR_WRITE_UUID || value == null) {
                        if (responseNeeded) {
                            gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_FAILURE, 0, null)
                        }
                        return
                    }
                    if (value.size > MAX_BLE_WRITE_BYTES) {
                        if (responseNeeded) {
                            gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_INVALID_ATTRIBUTE_LENGTH, 0, null)
                        }
                        return
                    }
                    if (preparedWrite) {
                        val buf = bleWriteBuffers.computeIfAbsent(device.address) { ByteArrayOutputStream() }
                        val ok = synchronized(buf) {
                            if (buf.size() + value.size > MAX_BLE_WRITE_BYTES) {
                                false
                            } else {
                                buf.write(value)
                                true
                            }
                        }
                        if (!ok) {
                            bleWriteBuffers.remove(device.address)
                            if (responseNeeded) {
                                gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_INVALID_ATTRIBUTE_LENGTH, 0, null)
                            }
                            return
                        }
                    } else {
                        handleProvisionPayload(String(value, Charsets.UTF_8))
                    }
                    if (responseNeeded) {
                        gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
                    }
                }

                override fun onExecuteWrite(device: BluetoothDevice, requestId: Int, execute: Boolean) {
                    val buf = bleWriteBuffers.remove(device.address)
                    val text = if (buf != null) {
                        synchronized(buf) { String(buf.toByteArray(), Charsets.UTF_8) }
                    } else {
                        ""
                    }
                    if (execute && text.isNotBlank()) {
                        handleProvisionPayload(text)
                    }
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
                }
            })

            val service = BluetoothGattService(SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
            service.addCharacteristic(
                BluetoothGattCharacteristic(
                    CHAR_WRITE_UUID,
                    BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
                    BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED_MITM
                )
            )
            service.addCharacteristic(
                BluetoothGattCharacteristic(
                    CHAR_STATUS_UUID,
                    BluetoothGattCharacteristic.PROPERTY_READ,
                    BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED_MITM
                )
            )
            gattServer?.addService(service)

            advertiser = adapter.bluetoothLeAdvertiser
            val settings = AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_POWER)
                .setConnectable(true)
                .setTimeout(0)
                .build()
            val data = AdvertiseData.Builder()
                .setIncludeDeviceName(false)
                .addServiceUuid(ParcelUuid(SERVICE_UUID))
                .build()
            val scanResp = AdvertiseData.Builder()
                .setIncludeDeviceName(true)
                .build()
            advertiser?.startAdvertising(settings, data, scanResp, advertiseCallback)
        } catch (_: Exception) {
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopBleGattServer() {
        bleWriteBuffers.clear()
        try { advertiser?.stopAdvertising(advertiseCallback) } catch (_: Exception) {}
        advertiser = null
        try { gattServer?.close() } catch (_: Exception) {}
        gattServer = null
    }

    private fun handleProvisionPayload(raw: String) {
        if (isAlreadyPaired()) return
        try {
            val obj = JSONObject(raw)
            val ssid = obj.optString("ssid").trim()
            val psk = obj.optString("psk")
            val ip = obj.optString("ip").trim()
            val code = obj.optString("code").trim()
            val pw = obj.optString("pw")
            if (ssid.isNotEmpty()) {
                connectWifi(ssid, psk)
            }
            onProvisionRequest(ssid, psk, ip, code, pw)
        } catch (_: Exception) {
        }
    }

    private fun startHttpServer() {
        val pool = Executors.newFixedThreadPool(4)
        httpPool = pool
        Thread {
            try {
                val ss = ServerSocket(HTTP_PORT)
                httpSocket = ss
                while (running) {
                    val client = ss.accept()
                    try {
                        pool.execute { handleHttpClient(client) }
                    } catch (_: Exception) {
                        try { client.close() } catch (_: Exception) {}
                    }
                }
            } catch (_: Exception) {
            }
        }.start()
    }

    private fun isAllowedHostHeader(hostHeader: String): Boolean {
        val host = hostHeader.trim().substringBefore(':').lowercase()
        if (host.isEmpty()) return false
        val localIp = localIpAddress().lowercase()
        return host == localIp || host == "127.0.0.1" || host == "localhost"
    }

    private fun isAllowedOriginHeader(originHeader: String): Boolean {
        val origin = originHeader.trim()
        if (origin.isEmpty()) return true
        val localIp = localIpAddress()
        if (localIp.isEmpty()) return false
        return origin.equals("http://$localIp:$HTTP_PORT", ignoreCase = true) ||
            origin.equals("http://127.0.0.1:$HTTP_PORT", ignoreCase = true) ||
            origin.equals("http://localhost:$HTTP_PORT", ignoreCase = true)
    }

    private fun handleHttpClient(sock: Socket) {
        try {
            sock.soTimeout = 4000
            val inp = BufferedInputStream(sock.getInputStream())
            val headerBuf = ByteArrayOutputStream()
            var matched = 0
            while (headerBuf.size() < 16384) {
                val b = inp.read()
                if (b < 0) break
                headerBuf.write(b)
                matched = when {
                    matched == 0 && b == '\r'.code -> 1
                    matched == 1 && b == '\n'.code -> 2
                    matched == 2 && b == '\r'.code -> 3
                    matched == 3 && b == '\n'.code -> 4
                    b == '\r'.code -> 1
                    else -> 0
                }
                if (matched == 4) break
            }
            if (matched != 4) {
                writeHttp(sock, "400 Bad Request", "application/json", "{\"error\":\"malformed headers\"}")
                return
            }
            val headerStr = String(headerBuf.toByteArray(), Charsets.UTF_8)
            val lines = headerStr.split("\r\n")
            val reqLine = lines.firstOrNull().orEmpty().split(" ")
            val method = reqLine.getOrNull(0).orEmpty()
            val path = reqLine.getOrNull(1).orEmpty().substringBefore('?')

            var contentLen = 0
            var contentType = ""
            var hostHeader = ""
            var originHeader = ""
            var pinHeader = ""
            for (l in lines.drop(1)) {
                val idx = l.indexOf(':')
                if (idx <= 0) continue
                val key = l.substring(0, idx).trim()
                val value = l.substring(idx + 1).trim()
                when {
                    key.equals("Content-Length", ignoreCase = true) -> {
                        val parsed = value.toIntOrNull()
                        if (parsed == null || parsed < 0) {
                            writeHttp(sock, "400 Bad Request", "application/json", "{\"error\":\"invalid content-length\"}")
                            return
                        }
                        if (parsed > MAX_HTTP_BODY_BYTES) {
                            writeHttp(sock, "413 Payload Too Large", "application/json", "{\"error\":\"body too large\"}")
                            return
                        }
                        contentLen = parsed
                    }
                    key.equals("Content-Type", ignoreCase = true) -> contentType = value
                    key.equals("Host", ignoreCase = true) -> hostHeader = value
                    key.equals("Origin", ignoreCase = true) -> originHeader = value
                    key.equals("X-Omalexy-Pin", ignoreCase = true) -> pinHeader = value
                }
            }
            if (!isAllowedHostHeader(hostHeader) || !isAllowedOriginHeader(originHeader)) {
                writeHttp(sock, "403 Forbidden", "application/json", "{\"error\":\"forbidden origin\"}")
                return
            }

            val bodyBytes = ByteArray(contentLen)
            var readTotal = 0
            while (readTotal < bodyBytes.size) {
                val n = inp.read(bodyBytes, readTotal, bodyBytes.size - readTotal)
                if (n <= 0) break
                readTotal += n
            }
            val bodyStr = String(bodyBytes, 0, readTotal, Charsets.UTF_8)

            when {
                method == "GET" && (path == "/" || path == "/index.html") -> {
                    writeHttp(sock, "200 OK", "text/html; charset=utf-8", setupHtml())
                }
                method == "GET" && path == "/api/status" -> {
                    val stateLabel = when {
                        WatchState.connected && WatchState.unlocked -> "connected"
                        WatchState.connected -> "paired"
                        else -> "offline"
                    }
                    val j = JSONObject()
                        .put("connected", WatchState.connected)
                        .put("unlocked", WatchState.unlocked)
                        .put("paired", isAlreadyPaired())
                        .put("host", WatchState.hostName)
                        .put("hostIp", WatchState.hostIp)
                        .put("discoveredIp", WatchState.discoveredIp)
                        .put("discoveredHost", WatchState.discoveredHost)
                        .put("watchIp", localIpAddress())
                        .put("state", stateLabel)
                    writeHttp(sock, "200 OK", "application/json", j.toString())
                }
                method == "POST" && path == "/api/discover" -> {
                    if (!verifyPin(pinHeader)) {
                        writeHttp(sock, "403 Forbidden", "application/json", "{\"error\":\"invalid pin\"}")
                        return
                    }
                    onDiscoverRequest()
                    writeHttp(sock, "200 OK", "application/json", "{\"ok\":true}")
                }
                method == "POST" && path == "/api/provision" -> {
                    if (isAlreadyPaired()) {
                        writeHttp(sock, "403 Forbidden", "application/json", "{\"error\":\"already paired\"}")
                        return
                    }
                    if (!contentType.substringBefore(';').trim().equals("application/json", ignoreCase = true)) {
                        writeHttp(sock, "415 Unsupported Media Type", "application/json", "{\"error\":\"json required\"}")
                        return
                    }
                    val obj = try {
                        JSONObject(bodyStr)
                    } catch (_: Exception) {
                        writeHttp(sock, "400 Bad Request", "application/json", "{\"error\":\"invalid json\"}")
                        return
                    }
                    val pin = pinHeader.ifEmpty { obj.optString("pin") }
                    if (!verifyPin(pin)) {
                        writeHttp(sock, "403 Forbidden", "application/json", "{\"error\":\"invalid pin\"}")
                        return
                    }
                    val ssid = obj.optString("ssid").trim()
                    val psk = obj.optString("psk")
                    val ip = obj.optString("ip").trim()
                    val code = obj.optString("code").trim()
                    if (ssid.isNotEmpty()) {
                        if (!connectWifi(ssid, psk)) {
                            writeHttp(sock, "400 Bad Request", "application/json", "{\"error\":\"invalid wifi config\"}")
                            return
                        }
                    }
                    // Never accept plaintext laptop passwords over unencrypted HTTP.
                    onProvisionRequest(ssid, psk, ip, code, "")
                    writeHttp(sock, "200 OK", "application/json", "{\"ok\":true}")
                }
                else -> {
                    writeHttp(sock, "404 Not Found", "application/json", "{\"error\":\"not found\"}")
                }
            }
        } catch (_: Exception) {
        } finally {
            try { sock.close() } catch (_: Exception) {}
        }
    }

    private fun writeHttp(sock: Socket, status: String, contentType: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val headers = "HTTP/1.1 $status\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "X-Content-Type-Options: nosniff\r\n" +
            "X-Frame-Options: DENY\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n"
        val out = sock.getOutputStream()
        out.write(headers.toByteArray(Charsets.UTF_8))
        out.write(bytes)
        out.flush()
    }

    private fun setupHtml(): String = """
        <!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
        <title>Omalexy Watch Setup</title>
        <style>body{font-family:system-ui,sans-serif;background:#0a0a0a;color:#ededed;max-width:440px;margin:24px auto;padding:0 16px}
        .card{background:#141414;border:1px solid #262626;border-radius:12px;padding:16px;margin-bottom:16px}
        input,button{width:100%;box-sizing:border-box;padding:10px 12px;border-radius:8px;margin-top:8px;font-size:14px}
        input{background:#1c1c1c;color:#fff;border:1px solid #333}
        button{background:#ededed;color:#0a0a0a;border:0;font-weight:600;cursor:pointer}
        button.sec{background:#1c1c1c;color:#ededed;border:1px solid #333}
        pre{font-size:12px;color:#3291ff;white-space:pre-wrap}</style></head><body>
        <h2>Omalexy Watch Setup</h2>
        <div class="card"><pre id="st">Loading...</pre>
        <input id="pin" placeholder="Setup PIN shown on watch">
        <button class="sec" onclick="disc()">Discover Laptop on LAN</button></div>
        <div class="card"><strong>Connect to Laptop</strong>
        <input id="ip" placeholder="Laptop IP (e.g. 192.168.1.16)">
        <input id="code" placeholder="6-digit pairing code">
        <button onclick="save(false)">Pair Laptop</button></div>
        <div class="card"><strong>Switch Wi-Fi Network</strong>
        <input id="ssid" placeholder="Wi-Fi SSID">
        <input id="psk" type="password" placeholder="Wi-Fi Password">
        <button onclick="save(true)">Join Wi-Fi &amp; Pair</button></div>
        <script>
        async function refresh(){const r=await fetch('/api/status').then(x=>x.json());
        document.getElementById('st').textContent='State: '+r.state+'\nHost: '+(r.hostIp||'none')+'\nDiscovered: '+(r.discoveredIp||'none');
        if(!document.getElementById('ip').value&&r.discoveredIp)document.getElementById('ip').value=r.discoveredIp;}
        async function disc(){const pin=document.getElementById('pin').value;
        await fetch('/api/discover',{method:'POST',headers:{'X-Omalexy-Pin':pin}});setTimeout(refresh,1500);}
        async function save(withWifi){
          const pin=document.getElementById('pin').value;
          await fetch('/api/provision',{method:'POST',headers:{'Content-Type':'application/json','X-Omalexy-Pin':pin},
          body:JSON.stringify({ssid:withWifi?document.getElementById('ssid').value:'',
          psk:withWifi?document.getElementById('psk').value:'',
          ip:document.getElementById('ip').value,code:document.getElementById('code').value})});
          setTimeout(refresh,1200);
        }
        refresh();setInterval(refresh,4000);
        </script></body></html>
    """.trimIndent()
}
