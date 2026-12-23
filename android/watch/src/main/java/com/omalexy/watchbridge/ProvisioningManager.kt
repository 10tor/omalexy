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
import java.net.URLDecoder
import java.util.UUID

/**
 * Enables zero-ADB setup on new Wi-Fi networks or new Omalexy laptops via:
 * 1. Local Web Setup portal on http://<watch-ip>:45925/
 * 2. BLE GATT provisioning service ("Omalexy-Watch", UUID 0000FE55-...)
 */
class ProvisioningManager(
    private val context: Context,
    private val onProvisionRequest: (ssid: String, psk: String, ip: String, code: String, pw: String) -> Unit,
    private val onDiscoverRequest: () -> Unit,
) {
    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("0000FE55-0000-1000-8000-00805F9B34FB")
        val CHAR_WRITE_UUID: UUID = UUID.fromString("0000FE56-0000-1000-8000-00805F9B34FB")
        val CHAR_STATUS_UUID: UUID = UUID.fromString("0000FE57-0000-1000-8000-00805F9B34FB")
        const val HTTP_PORT = 45925
    }

    @Volatile private var running = false
    private var httpSocket: ServerSocket? = null
    private var gattServer: BluetoothGattServer? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private val bleWriteBuffer = ByteArrayOutputStream()

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {}
        override fun onStartFailure(errorCode: Int) {}
    }

    fun start() {
        if (running) return
        running = true
        startHttpServer()
        startBleGattServer()
    }

    fun stop() {
        running = false
        try { httpSocket?.close() } catch (_: Exception) {}
        httpSocket = null
        stopBleGattServer()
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
        if (ssid.isBlank()) return false
        return try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            if (!wm.isWifiEnabled) wm.isWifiEnabled = true
            val cfg = WifiConfiguration().apply {
                SSID = "\"${ssid.replace("\"", "")}\""
                if (password.isBlank()) {
                    allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE)
                } else {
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
            val ok = wm.enableNetwork(netId, true)
            wm.saveConfiguration()
            wm.reconnect()
            ok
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
                override fun onCharacteristicReadRequest(
                    device: BluetoothDevice,
                    requestId: Int,
                    offset: Int,
                    characteristic: BluetoothGattCharacteristic
                ) {
                    if (characteristic.uuid == CHAR_STATUS_UUID) {
                        val status = JSONObject()
                            .put("connected", WatchState.connected)
                            .put("unlocked", WatchState.unlocked)
                            .put("host", WatchState.hostName)
                            .put("ip", localIpAddress())
                            .put("discoveredIp", WatchState.discoveredIp)
                            .toString()
                            .toByteArray(Charsets.UTF_8)
                        val slice = if (offset < status.size) status.copyOfRange(offset, status.size) else ByteArray(0)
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
                    if (characteristic.uuid == CHAR_WRITE_UUID && value != null) {
                        val text = String(value, Charsets.UTF_8)
                        if (preparedWrite) {
                            synchronized(bleWriteBuffer) { bleWriteBuffer.write(value) }
                        } else {
                            handleProvisionPayload(text)
                        }
                        if (responseNeeded) {
                            gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
                        }
                    } else if (responseNeeded) {
                        gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_FAILURE, 0, null)
                    }
                }

                override fun onExecuteWrite(device: BluetoothDevice, requestId: Int, execute: Boolean) {
                    val text = synchronized(bleWriteBuffer) {
                        val s = String(bleWriteBuffer.toByteArray(), Charsets.UTF_8)
                        bleWriteBuffer.reset()
                        s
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
                    BluetoothGattCharacteristic.PERMISSION_WRITE
                )
            )
            service.addCharacteristic(
                BluetoothGattCharacteristic(
                    CHAR_STATUS_UUID,
                    BluetoothGattCharacteristic.PROPERTY_READ,
                    BluetoothGattCharacteristic.PERMISSION_READ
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
        try { advertiser?.stopAdvertising(advertiseCallback) } catch (_: Exception) {}
        advertiser = null
        try { gattServer?.close() } catch (_: Exception) {}
        gattServer = null
    }

    private fun handleProvisionPayload(raw: String) {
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
        Thread {
            try {
                val ss = ServerSocket(HTTP_PORT)
                httpSocket = ss
                while (running) {
                    val client = ss.accept()
                    Thread { handleHttpClient(client) }.start()
                }
            } catch (_: Exception) {
            }
        }.start()
    }

    private fun handleHttpClient(sock: Socket) {
        try {
            sock.soTimeout = 4000
            val inp = BufferedInputStream(sock.getInputStream())
            val headerBuf = ByteArrayOutputStream()
            var prev = 0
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
                prev = b
            }
            val headerStr = String(headerBuf.toByteArray(), Charsets.UTF_8)
            val lines = headerStr.split("\r\n")
            val reqLine = lines.firstOrNull().orEmpty().split(" ")
            val method = reqLine.getOrNull(0).orEmpty()
            val path = reqLine.getOrNull(1).orEmpty()

            var contentLen = 0
            for (l in lines) {
                if (l.startsWith("Content-Length:", ignoreCase = true)) {
                    contentLen = l.substringAfter(":").trim().toIntOrNull() ?: 0
                }
            }
            val bodyBytes = ByteArray(contentLen.coerceIn(0, 8192))
            var readTotal = 0
            while (readTotal < bodyBytes.size) {
                val n = inp.read(bodyBytes, readTotal, bodyBytes.size - readTotal)
                if (n <= 0) break
                readTotal += n
            }
            val bodyStr = String(bodyBytes, 0, readTotal, Charsets.UTF_8)

            when {
                method == "GET" && path == "/api/status" -> {
                    val j = JSONObject()
                        .put("connected", WatchState.connected)
                        .put("unlocked", WatchState.unlocked)
                        .put("host", WatchState.hostName)
                        .put("hostIp", WatchState.hostIp)
                        .put("discoveredIp", WatchState.discoveredIp)
                        .put("discoveredHost", WatchState.discoveredHost)
                        .put("watchIp", localIpAddress())
                        .put("status", WatchState.statusText)
                    writeHttp(sock, "200 OK", "application/json", j.toString())
                }
                method == "POST" && path == "/api/discover" -> {
                    onDiscoverRequest()
                    writeHttp(sock, "200 OK", "application/json", "{\"ok\":true}")
                }
                method == "POST" && path == "/api/provision" -> {
                    val params = parseFormOrJson(bodyStr)
                    val ssid = params["ssid"].orEmpty().trim()
                    val psk = params["psk"].orEmpty()
                    val ip = params["ip"].orEmpty().trim()
                    val code = params["code"].orEmpty().trim()
                    val pw = params["pw"].orEmpty()
                    if (ssid.isNotEmpty()) connectWifi(ssid, psk)
                    onProvisionRequest(ssid, psk, ip, code, pw)
                    writeHttp(sock, "200 OK", "application/json", "{\"ok\":true}")
                }
                else -> {
                    writeHttp(sock, "200 OK", "text/html; charset=utf-8", setupHtml())
                }
            }
        } catch (_: Exception) {
        } finally {
            try { sock.close() } catch (_: Exception) {}
        }
    }

    private fun parseFormOrJson(body: String): Map<String, String> {
        val t = body.trim()
        val map = mutableMapOf<String, String>()
        if (t.startsWith("{")) {
            val obj = JSONObject(t)
            for (k in obj.keys()) map[k] = obj.optString(k)
            return map
        }
        for (pair in t.split("&")) {
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val k = URLDecoder.decode(pair.substring(0, idx), "UTF-8")
                val v = URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                map[k] = v
            }
        }
        return map
    }

    private fun writeHttp(sock: Socket, status: String, contentType: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val headers = "HTTP/1.1 $status\r\nContent-Type: $contentType\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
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
        <button class="sec" onclick="disc()">Discover Laptop on LAN</button></div>
        <div class="card"><strong>Connect to Laptop</strong>
        <input id="ip" placeholder="Laptop IP (e.g. 192.168.1.16)">
        <input id="code" placeholder="6-digit pairing code">
        <input id="pw" type="password" placeholder="Optional laptop password (1-time unlock)">
        <button onclick="save(false)">Pair Laptop</button></div>
        <div class="card"><strong>Switch Wi-Fi Network</strong>
        <input id="ssid" placeholder="Wi-Fi SSID">
        <input id="psk" type="password" placeholder="Wi-Fi Password">
        <button onclick="save(true)">Join Wi-Fi &amp; Pair</button></div>
        <script>
        async function refresh(){const r=await fetch('/api/status').then(x=>x.json());
        document.getElementById('st').textContent=r.status+'\nHost: '+(r.hostIp||'none')+'\nDiscovered: '+(r.discoveredIp||'none');
        if(!document.getElementById('ip').value&&r.discoveredIp)document.getElementById('ip').value=r.discoveredIp;}
        async function disc(){await fetch('/api/discover',{method:'POST'});setTimeout(refresh,1500);}
        async function save(withWifi){
          await fetch('/api/provision',{method:'POST',headers:{'Content-Type':'application/json'},
          body:JSON.stringify({ssid:withWifi?document.getElementById('ssid').value:'',
          psk:withWifi?document.getElementById('psk').value:'',
          ip:document.getElementById('ip').value,code:document.getElementById('code').value,
          pw:document.getElementById('pw').value})});
          setTimeout(refresh,1200);
        }
        refresh();setInterval(refresh,4000);
        </script></body></html>
    """.trimIndent()
}
