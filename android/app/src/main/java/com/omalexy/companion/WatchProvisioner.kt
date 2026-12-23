package com.omalexy.companion

import android.annotation.SuppressLint
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import org.json.JSONObject
import java.util.UUID

object WatchProvisioner {
    private val SERVICE_UUID: UUID = UUID.fromString("0000FE55-0000-1000-8000-00805F9B34FB")
    private val CHAR_WRITE_UUID: UUID = UUID.fromString("0000FE56-0000-1000-8000-00805F9B34FB")

    @SuppressLint("MissingPermission")
    fun provisionViaBle(
        context: Context,
        ssid: String,
        psk: String,
        laptopIp: String,
        pairCode: String,
        laptopPassword: String,
        onStatus: (String) -> Unit,
    ) {
        val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = bm?.adapter
        val scanner = adapter?.bluetoothLeScanner
        if (adapter == null || !adapter.isEnabled || scanner == null) {
            onStatus("Enable Bluetooth on phone first")
            return
        }

        val mainHandler = Handler(Looper.getMainLooper())
        var finished = false
        var activeGatt: BluetoothGatt? = null

        val payload = JSONObject()
            .put("ssid", ssid.trim())
            .put("psk", psk)
            .put("ip", laptopIp.trim())
            .put("code", pairCode.trim())
            .put("pw", laptopPassword)
            .toString()
            .toByteArray(Charsets.UTF_8)

        onStatus("Scanning for Watch BLE setup...")

        val scanCb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                if (finished) return
                finished = true
                try { scanner.stopScan(this) } catch (_: Exception) {}
                onStatus("Found watch (${result.device.address}), writing config...")
                activeGatt = result.device.connectGatt(context, false, object : BluetoothGattCallback() {
                    override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                        if (newState == BluetoothProfile.STATE_CONNECTED) {
                            gatt.requestMtu(247)
                        } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                            gatt.close()
                        }
                    }

                    override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
                        gatt.discoverServices()
                    }

                    override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                        val svc = gatt.getService(SERVICE_UUID)
                        val ch = svc?.getCharacteristic(CHAR_WRITE_UUID)
                        if (ch == null) {
                            onStatus("Watch BLE setup service not found")
                            gatt.disconnect()
                            return
                        }
                        @Suppress("DEPRECATION")
                        ch.value = payload
                        ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                        @Suppress("DEPRECATION")
                        val started = gatt.writeCharacteristic(ch)
                        if (!started) {
                            onStatus("Failed to write BLE config")
                            gatt.disconnect()
                        }
                    }

                    override fun onCharacteristicWrite(
                        gatt: BluetoothGatt,
                        characteristic: BluetoothGattCharacteristic,
                        status: Int
                    ) {
                        onStatus(
                            if (status == BluetoothGatt.GATT_SUCCESS) {
                                "Provisioned watch over BLE! Waiting for Wi-Fi..."
                            } else {
                                "BLE write error ($status)"
                            }
                        )
                        gatt.disconnect()
                    }
                })
            }

            override fun onScanFailed(errorCode: Int) {
                if (!finished) {
                    finished = true
                    onStatus("BLE scan failed ($errorCode)")
                }
            }
        }

        val filters = listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE_UUID)).build())
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        try {
            scanner.startScan(filters, settings, scanCb)
        } catch (e: Exception) {
            onStatus("BLE permission needed: ${e.message}")
            return
        }

        mainHandler.postDelayed({
            if (!finished) {
                finished = true
                try { scanner.stopScan(scanCb) } catch (_: Exception) {}
                try { activeGatt?.close() } catch (_: Exception) {}
                onStatus("Watch BLE setup not found nearby")
            }
        }, 12000L)
    }
}
