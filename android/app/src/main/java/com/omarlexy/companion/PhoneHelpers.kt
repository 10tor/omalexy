package com.omarlexy.companion

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Telephony
import android.telecom.TelecomManager
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

object PhoneHelpers {
    private var alarmPlayer: MediaPlayer? = null
    @Volatile
    private var torchLoopRunning = false

    fun readTelemetry(context: Context): JSONObject {
        val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        val wifi = if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) "Wi-Fi" else "Offline"

        return JSONObject()
            .put("type", "telemetry")
            .put("battery", pct)
            .put("charging", charging)
            .put("wifi", wifi)
    }

    fun listDirectory(path: String): JSONArray {
        val target = File(if (path.isBlank()) "/sdcard" else path)
        val arr = JSONArray()
        val children = target.listFiles() ?: return arr
        children.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() })).forEach { f ->
            arr.put(
                JSONObject()
                    .put("name", f.name)
                    .put("path", f.absolutePath)
                    .put("isDir", f.isDirectory)
                    .put("size", if (f.isFile) f.length() else 0L)
            )
        }
        return arr
    }

    fun createDownloadOutputStream(context: Context, fileName: String): Pair<OutputStream?, String> {
        val clean = fileName.replace("/", "_").replace("\\", "_").ifBlank { "transfer.bin" }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, clean)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Omarlexy")
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            val stream = uri?.let { context.contentResolver.openOutputStream(it) }
            Pair(stream, "Downloads/Omarlexy/$clean")
        } else {
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Omarlexy")
            dir.mkdirs()
            val out = File(dir, clean)
            Pair(FileOutputStream(out), out.absolutePath)
        }
    }

    fun queryDisplayNameAndSize(context: Context, uri: Uri): Pair<String, Long> {
        var name = "shared_file"
        var size = -1L
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nIdx >= 0) name = cursor.getString(nIdx) ?: name
                if (sIdx >= 0) size = cursor.getLong(sIdx)
            }
        }
        return Pair(name, size)
    }

    fun readSmsThreads(context: Context): JSONArray {
        val arr = JSONArray()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) {
            return arr
        }
        val seen = HashSet<String>()
        context.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI,
            arrayOf(Telephony.Sms.THREAD_ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
            null,
            null,
            Telephony.Sms.DATE + " DESC"
        )?.use { cursor ->
            while (cursor.moveToNext() && arr.length() < 30) {
                val tid = cursor.getString(0) ?: continue
                if (!seen.add(tid)) continue
                arr.put(
                    JSONObject()
                        .put("threadId", tid)
                        .put("address", cursor.getString(1) ?: "")
                        .put("snippet", cursor.getString(2) ?: "")
                )
            }
        }
        return arr
    }

    fun sendSms(context: Context, address: String, body: String): Boolean {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            return false
        }
        return try {
            val sms = context.getSystemService(SmsManager::class.java)
            val parts = sms.divideMessage(body)
            sms.sendMultipartTextMessage(address, null, parts, null, null)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun startFindPhoneAlarm(context: Context) {
        stopFindPhoneAlarm(context)
        LinkState.ringingAlarm.value = true
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            am.setStreamVolume(AudioManager.STREAM_ALARM, maxVol, 0)

            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            val player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                setDataSource(context, uri)
                isLooping = true
                prepare()
                start()
            }
            alarmPlayer = player
        } catch (_: Exception) {
        }

        // Pulse rear camera torch as visual beacon
        torchLoopRunning = true
        Thread {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val camId = cm.cameraIdList.firstOrNull()
            var on = false
            while (torchLoopRunning && camId != null) {
                on = !on
                try {
                    cm.setTorchMode(camId, on)
                    Thread.sleep(350)
                } catch (_: Exception) {
                    break
                }
            }
            if (camId != null) {
                try {
                    cm.setTorchMode(camId, false)
                } catch (_: Exception) {
                }
            }
        }.start()
    }

    fun stopFindPhoneAlarm(context: Context) {
        torchLoopRunning = false
        LinkState.ringingAlarm.value = false
        try {
            alarmPlayer?.stop()
            alarmPlayer?.release()
        } catch (_: Exception) {
        }
        alarmPlayer = null
    }

    @Suppress("DEPRECATION")
    fun answerIncomingCall(context: Context): Pair<Boolean, String> {
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        val isCellularRinging = try {
            tm?.callState == TelephonyManager.CALL_STATE_RINGING
        } catch (_: Exception) {
            false
        }
        if (isCellularRinging && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED
        ) {
            try {
                val telecom = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
                telecom.acceptRingingCall()
                return Pair(true, "Answered incoming call")
            } catch (_: Exception) {
            }
        }
        if (OmarlexyNotificationListener.answerCallFromNotification()) {
            return Pair(true, "Answered call from notification")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED
        ) {
            return try {
                val telecom = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
                telecom.acceptRingingCall()
                Pair(true, "Answered incoming call")
            } catch (e: Exception) {
                Pair(false, "Unable to answer call: ${e.message}")
            }
        }
        return Pair(false, "Grant Answer Phone Calls or Notification Access on phone")
    }

    @Suppress("DEPRECATION")
    fun endOrDeclineCall(context: Context): Pair<Boolean, String> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED
        ) {
            try {
                val telecom = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
                if (telecom.endCall()) {
                    return Pair(true, "Ended call")
                }
            } catch (_: Exception) {
            }
        }
        if (OmarlexyNotificationListener.declineCallFromNotification()) {
            return Pair(true, "Declined call")
        }
        return Pair(false, "Unable to end call (grant Answer Calls or Notification Access)")
    }

    @Suppress("DEPRECATION")
    fun toggleCallMute(context: Context): Boolean {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val next = !am.isMicrophoneMute
        am.isMicrophoneMute = next
        return next
    }

    @Suppress("DEPRECATION")
    fun toggleCallSpeaker(context: Context): Boolean {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val next = !am.isSpeakerphoneOn
        am.isSpeakerphoneOn = next
        return next
    }
}
