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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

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
        val scanStopped = AtomicBoolean(false)
        val finished = AtomicBoolean(false)
        val activeGatt = AtomicReference<BluetoothGatt?>(null)

        fun finish(msg: String?, gatt: BluetoothGatt? = activeGatt.getAndSet(null)) {
            if (!finished.compareAndSet(false, true)) return
            mainHandler.removeCallbacksAndMessages(null)
            try { gatt?.disconnect() } catch (_: Exception) {}
            try { gatt?.close() } catch (_: Exception) {}
            if (msg != null) onStatus(msg)
        }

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
                if (!scanStopped.compareAndSet(false, true)) return
                try { scanner.stopScan(this) } catch (_: Exception) {}
                onStatus("Found watch (${result.device.address}), writing config...")
                mainHandler.postDelayed({
                    finish("Watch BLE provisioning timed out")
                }, 20000L)
                val gattRef = result.device.connectGatt(context, false, object : BluetoothGattCallback() {
                    override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                        if (finished.get()) {
                            try { gatt.close() } catch (_: Exception) {}
                            return
                        }
                        if (status != BluetoothGatt.GATT_SUCCESS && newState != BluetoothProfile.STATE_DISCONNECTED) {
                            finish("Watch BLE connection error ($status)", gatt)
                            return
                        }
                        if (newState == BluetoothProfile.STATE_CONNECTED) {
                            gatt.requestMtu(247)
                        } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                            finish("Watch BLE disconnected", gatt)
                        }
                    }

                    override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
                        if (finished.get()) return
                        if (status != BluetoothGatt.GATT_SUCCESS) {
                            finish("BLE MTU negotiation failed ($status)", gatt)
                            return
                        }
                        if (payload.size > mtu - 3) {
                            finish("BLE payload exceeds negotiated MTU ($mtu)", gatt)
                            return
                        }
                        gatt.discoverServices()
                    }

                    override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                        if (finished.get()) return
                        if (status != BluetoothGatt.GATT_SUCCESS) {
                            finish("Watch BLE service discovery failed ($status)", gatt)
                            return
                        }
                        val svc = gatt.getService(SERVICE_UUID)
                        val ch = svc?.getCharacteristic(CHAR_WRITE_UUID)
                        if (ch == null) {
                            finish("Watch BLE setup service not found", gatt)
                            return
                        }
                        @Suppress("DEPRECATION")
                        ch.value = payload
                        ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                        @Suppress("DEPRECATION")
                        val started = gatt.writeCharacteristic(ch)
                        if (!started) {
                            finish("Failed to write BLE config", gatt)
                        }
                    }

                    override fun onCharacteristicWrite(
                        gatt: BluetoothGatt,
                        characteristic: BluetoothGattCharacteristic,
                        status: Int
                    ) {
                        val msg = if (status == BluetoothGatt.GATT_SUCCESS) {
                            "Provisioned watch over BLE! Waiting for Wi-Fi..."
                        } else {
                            "BLE write error ($status)"
                        }
                        finish(msg, gatt)
                    }
                })
                if (gattRef == null) {
                    finish("Failed to open BLE connection")
                } else if (finished.get()) {
                    try { gattRef.close() } catch (_: Exception) {}
                } else {
                    activeGatt.set(gattRef)
                }
            }

            override fun onScanFailed(errorCode: Int) {
                scanStopped.set(true)
                finish("BLE scan failed ($errorCode)")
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
            if (scanStopped.compareAndSet(false, true)) {
                try { scanner.stopScan(scanCb) } catch (_: Exception) {}
                finish("Watch BLE setup not found nearby")
            }
        }, 12000L)
    }
}
