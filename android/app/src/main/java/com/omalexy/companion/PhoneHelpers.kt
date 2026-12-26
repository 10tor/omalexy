package com.omalexy.companion

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Telephony
import android.telecom.TelecomManager
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import android.util.Base64
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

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

    fun sanitizeSdcardFile(path: String): File? {
        val root = File("/sdcard").canonicalFile
        val requested = if (path.isBlank() || path == "/") root else File(path)
        return try {
            val canon = requested.canonicalFile
            if (canon == root || canon.path.startsWith(root.path + File.separator)) canon else null
        } catch (_: Exception) {
            null
        }
    }

    fun listDirectoryChecked(path: String): Pair<Boolean, JSONArray> {
        val target = sanitizeSdcardFile(path) ?: return Pair(false, JSONArray())
        val arr = JSONArray()
        val children = target.listFiles() ?: return Pair(true, arr)
        data class EntryMeta(val file: File, val isDir: Boolean, val lowerName: String, val size: Long, val mtimeMs: Long)
        val metas = ArrayList<EntryMeta>(children.size)
        for (f in children) {
            val isDir = f.isDirectory
            metas.add(EntryMeta(f, isDir, f.name.lowercase(), if (isDir) 0L else f.length(), f.lastModified()))
        }
        metas.sortWith(compareBy<EntryMeta>({ !it.isDir }, { it.lowerName }))
        for (m in metas) {
            arr.put(
                JSONObject()
                    .put("name", m.file.name)
                    .put("path", m.file.absolutePath)
                    .put("isDir", m.isDir)
                    .put("size", m.size)
                    .put("mtimeMs", m.mtimeMs)
            )
        }
        return Pair(true, arr)
    }

    fun listDirectory(path: String): JSONArray = listDirectoryChecked(path).second

    fun statPath(path: String): JSONObject {
        val f = sanitizeSdcardFile(path)
            ?: return JSONObject().put("ok", false).put("error", "Permission denied")
        if (!f.exists()) {
            return JSONObject().put("ok", true).put("exists", false)
        }
        return JSONObject()
            .put("ok", true)
            .put("exists", true)
            .put("isDir", f.isDirectory)
            .put("size", if (f.isFile) f.length() else 0L)
            .put("mtimeMs", f.lastModified())
    }

    private data class CachedRaf(
        val raf: RandomAccessFile,
        val mode: String,
        val fileKey: Any?,
        var lastUsedMs: Long,
        val ioLock: Any = Any(),
        var refCount: Int = 0,
        var closed: Boolean = false,
        var doomed: Boolean = false,
    )
    private val rafCacheLock = Any()
    private val rafCache = LinkedHashMap<String, CachedRaf>(8, 0.75f, true)
    private const val MAX_CACHED_RAFS = 4
    private const val RAF_IDLE_TTL_MS = 10_000L

    private fun closeRafQuietly(entry: CachedRaf) {
        val shouldClose = synchronized(rafCacheLock) {
            if (entry.closed || entry.refCount > 0) {
                entry.doomed = true
                false
            } else {
                entry.closed = true
                true
            }
        }
        if (shouldClose) {
            try { entry.raf.close() } catch (_: Exception) {}
        }
    }

    private fun readBasicAttrs(f: File): BasicFileAttributes? {
        return try {
            Files.readAttributes(f.toPath(), BasicFileAttributes::class.java)
        } catch (_: Exception) {
            null
        }
    }

    private fun readFileKey(f: File): Any? = readBasicAttrs(f)?.fileKey()

    fun closeCachedFiles(path: String? = null) {
        val toClose = ArrayList<CachedRaf>()
        synchronized(rafCacheLock) {
            if (path == null) {
                toClose.addAll(rafCache.values)
                rafCache.clear()
            } else {
                val it = rafCache.entries.iterator()
                while (it.hasNext()) {
                    val e = it.next()
                    if (e.key.startsWith("$path|")) {
                        toClose.add(e.value)
                        it.remove()
                    }
                }
            }
        }
        for (entry in toClose) {
            closeRafQuietly(entry)
        }
    }

    private fun <T> withCachedRaf(
        f: File,
        mode: String,
        alreadyCanonical: Boolean = false,
        initialAttrs: BasicFileAttributes? = null,
        block: (RandomAccessFile) -> T,
    ): T {
        val canonical = if (alreadyCanonical) f.path else f.canonicalPath
        val key = "$canonical|$mode"
        val attrs = initialAttrs ?: readBasicAttrs(f)
        val currentKey = attrs?.fileKey()
        val existsNow = attrs != null
        val now = android.os.SystemClock.elapsedRealtime()
        val toClose = ArrayList<CachedRaf>()
        val entry: CachedRaf
        synchronized(rafCacheLock) {
            // Evict expired descriptors first.
            val iter = rafCache.entries.iterator()
            while (iter.hasNext()) {
                val e = iter.next()
                if (now - e.value.lastUsedMs > RAF_IDLE_TTL_MS) {
                    toClose.add(e.value)
                    iter.remove()
                }
            }
            var cached = rafCache[key]
            if (cached != null && currentKey != null && cached.fileKey != null && cached.fileKey != currentKey) {
                toClose.add(cached)
                rafCache.remove(key)
                cached = null
            } else if (cached != null && !existsNow) {
                toClose.add(cached)
                rafCache.remove(key)
                cached = null
            }
            if (cached == null) {
                if (rafCache.size >= MAX_CACHED_RAFS) {
                    val eldest = rafCache.entries.iterator()
                    if (eldest.hasNext()) {
                        toClose.add(eldest.next().value)
                        eldest.remove()
                    }
                }
                val raf = try {
                    RandomAccessFile(canonical, mode)
                } catch (e: Throwable) {
                    toClose.forEach { closeRafQuietly(it) }
                    toClose.clear()
                    throw e
                }
                val openedKey = readFileKey(File(canonical))
                cached = CachedRaf(raf, mode, openedKey, now)
                rafCache[key] = cached
            } else {
                cached.lastUsedMs = now
            }
            cached.refCount++
            entry = cached
        }
        for (old in toClose) {
            closeRafQuietly(old)
        }
        try {
            return synchronized(entry.ioLock) {
                block(entry.raf)
            }
        } catch (e: Throwable) {
            synchronized(rafCacheLock) {
                if (rafCache[key] === entry) rafCache.remove(key)
                entry.doomed = true
            }
            throw e
        } finally {
            var closeNow = false
            synchronized(rafCacheLock) {
                entry.refCount--
                if (entry.refCount == 0 && entry.doomed && !entry.closed) {
                    entry.closed = true
                    closeNow = true
                }
            }
            if (closeNow) {
                try { entry.raf.close() } catch (_: Exception) {}
            }
        }
    }

    fun readFileRange(path: String, offset: Long, length: Int): JSONObject {
        val f = sanitizeSdcardFile(path)
            ?: return JSONObject().put("ok", false).put("error", "Permission denied")
        val attrs = readBasicAttrs(f)
            ?: return JSONObject().put("ok", false).put("error", "Not found")
        if (attrs.isDirectory) return JSONObject().put("ok", false).put("error", "Is a directory")
        return try {
            val want = length.coerceIn(0, 512 * 1024)
            withCachedRaf(f, "r", alreadyCanonical = true, initialAttrs = attrs) { raf ->
                val total = raf.length()
                if (offset >= total || want == 0) {
                    return@withCachedRaf JSONObject().put("ok", true).put("dataBase64", "").put("eof", true)
                }
                raf.seek(offset.coerceAtLeast(0L))
                val toRead = minOf(want.toLong(), total - offset).toInt()
                val buf = ByteArray(toRead)
                var read = 0
                while (read < toRead) {
                    val n = raf.read(buf, read, toRead - read)
                    if (n <= 0) break
                    read += n
                }
                val b64 = Base64.encodeToString(buf, 0, read, Base64.NO_WRAP)
                JSONObject()
                    .put("ok", true)
                    .put("dataBase64", b64)
                    .put("eof", offset + read >= total)
            }
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", e.message ?: "Read failed")
        }
    }

    fun writeFileRange(path: String, offset: Long, data: ByteArray, create: Boolean, truncate: Boolean): JSONObject {
        val f = sanitizeSdcardFile(path)
            ?: return JSONObject().put("ok", false).put("error", "Permission denied")
        return try {
            if (create) f.parentFile?.mkdirs()
            val attrs = readBasicAttrs(f)
            if (attrs == null && !create) {
                return JSONObject().put("ok", false).put("error", "Not found")
            }
            if (truncate) closeCachedFiles(f.path)
            withCachedRaf(f, "rw", alreadyCanonical = true, initialAttrs = attrs) { raf ->
                if (truncate) raf.setLength(0L)
                raf.seek(offset.coerceAtLeast(0L))
                if (data.isNotEmpty()) raf.write(data)
            }
            JSONObject().put("ok", true).put("written", data.size)
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", e.message ?: "Write failed")
        }
    }

    fun mkdirPath(path: String): JSONObject {
        val f = sanitizeSdcardFile(path)
            ?: return JSONObject().put("ok", false).put("error", "Permission denied")
        if (f.exists()) return JSONObject().put("ok", f.isDirectory).put("error", if (f.isDirectory) "" else "Exists")
        return if (f.mkdirs()) JSONObject().put("ok", true) else JSONObject().put("ok", false).put("error", "mkdir failed")
    }

    fun unlinkPath(path: String): JSONObject {
        val f = sanitizeSdcardFile(path)
            ?: return JSONObject().put("ok", false).put("error", "Permission denied")
        if (!f.exists()) return JSONObject().put("ok", false).put("error", "Not found")
        if (f.isDirectory) return JSONObject().put("ok", false).put("error", "Is a directory")
        closeCachedFiles(f.canonicalPath)
        return if (f.delete()) JSONObject().put("ok", true) else JSONObject().put("ok", false).put("error", "Delete failed")
    }

    fun rmdirPath(path: String): JSONObject {
        val f = sanitizeSdcardFile(path)
            ?: return JSONObject().put("ok", false).put("error", "Permission denied")
        if (!f.exists()) return JSONObject().put("ok", false).put("error", "Not found")
        if (!f.isDirectory) return JSONObject().put("ok", false).put("error", "Not a directory")
        val children = f.list()
        if (children != null && children.isNotEmpty()) {
            return JSONObject().put("ok", false).put("error", "Directory not empty")
        }
        closeCachedFiles(f.canonicalPath)
        return if (f.delete()) JSONObject().put("ok", true) else JSONObject().put("ok", false).put("error", "rmdir failed")
    }

    fun renamePath(fromPath: String, toPath: String): JSONObject {
        val from = sanitizeSdcardFile(fromPath)
        val to = sanitizeSdcardFile(toPath)
        if (from == null || to == null) return JSONObject().put("ok", false).put("error", "Permission denied")
        if (!from.exists()) return JSONObject().put("ok", false).put("error", "Not found")
        closeCachedFiles(from.canonicalPath)
        closeCachedFiles(to.canonicalPath)
        return if (from.renameTo(to)) JSONObject().put("ok", true) else JSONObject().put("ok", false).put("error", "Rename failed")
    }

    fun truncatePath(path: String, size: Long): JSONObject {
        val f = sanitizeSdcardFile(path)
            ?: return JSONObject().put("ok", false).put("error", "Permission denied")
        if (!f.exists()) return JSONObject().put("ok", false).put("error", "Not found")
        return try {
            closeCachedFiles(f.canonicalPath)
            withCachedRaf(f, "rw") { it.setLength(size.coerceAtLeast(0L)) }
            JSONObject().put("ok", true)
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", e.message ?: "Truncate failed")
        }
    }

    private val otpContextRegex = Regex(
        """(?i)(?:otp|code|pin|passcode|verification|verify|2fa|auth(?:entication)?|one[- ]time)[^0-9]{0,28}\b(\d{4,8})\b|\b(\d{4,8})\b[^0-9]{0,24}(?:is your|verification|otp|code|pin)"""
    )

    fun extractOtpCode(text: String): String? {
        if (text.isBlank()) return null
        val m = otpContextRegex.find(text) ?: return null
        val code = m.groupValues.drop(1).firstOrNull { it.isNotEmpty() } ?: return null
        if (code.length == 4 && code.toIntOrNull() in 1900..2100 && text.contains("copyright", ignoreCase = true)) {
            return null
        }
        return code
    }

    fun setPhoneDnd(context: Context, enabled: Boolean): Boolean {
        return try {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return false
            if (!nm.isNotificationPolicyAccessGranted) return false
            nm.setInterruptionFilter(
                if (enabled) NotificationManager.INTERRUPTION_FILTER_PRIORITY
                else NotificationManager.INTERRUPTION_FILTER_ALL
            )
            true
        } catch (_: Exception) {
            false
        }
    }

    fun createDownloadOutputStream(context: Context, fileName: String): Pair<OutputStream?, String> {
        val raw = fileName.replace("\u0000", "").replace("/", "_").replace("\\", "_")
            .replace("..", "_").trimStart('.').take(200)
        val clean = raw.ifBlank { "transfer.bin" }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, clean)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Omalexy")
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            val stream = uri?.let { context.contentResolver.openOutputStream(it) }
            Pair(stream, "Downloads/Omalexy/$clean")
        } else {
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Omalexy")
            dir.mkdirs()
            val dirCanon = dir.canonicalFile
            val out = File(dirCanon, clean).canonicalFile
            if (!out.path.startsWith(dirCanon.path + File.separator)) {
                return Pair(null, "")
            }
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
        val seen = HashSet<String>(64)
        try {
            // Collect per-thread snippets in one query, then fetch latest address/date in one batched query (no N+1).
            val threads = ArrayList<Pair<String, String>>(40)
            val threadIds = HashSet<String>(40)
            context.contentResolver.query(
                Telephony.Sms.Conversations.CONTENT_URI,
                arrayOf(Telephony.Sms.Conversations.THREAD_ID, Telephony.Sms.Conversations.SNIPPET),
                null,
                null,
                "${Telephony.Sms.DATE} DESC"
            )?.use { cursor ->
                while (cursor.moveToNext() && threads.size < 40) {
                    val tid = cursor.getString(0) ?: continue
                    if (!threadIds.add(tid)) continue
                    threads.add(tid to (cursor.getString(1) ?: ""))
                }
            }
            if (threads.isNotEmpty()) {
                val latestByThread = HashMap<String, Pair<String, Long>>(threads.size)
                val placeholders = threads.joinToString(",") { "?" }
                val args = Array(threads.size) { i -> threads[i].first }
                var batchOk = true
                var batchScanned = 0
                try {
                    context.contentResolver.query(
                        Telephony.Sms.CONTENT_URI,
                        arrayOf(Telephony.Sms.THREAD_ID, Telephony.Sms.ADDRESS, Telephony.Sms.DATE),
                        "${Telephony.Sms.THREAD_ID} IN ($placeholders)",
                        args,
                        "${Telephony.Sms.DATE} DESC"
                    )?.use { latest ->
                        while (latest.moveToNext() && latestByThread.size < threads.size && batchScanned < 4000) {
                            batchScanned++
                            val tid = latest.getString(0) ?: continue
                            if (latestByThread.containsKey(tid)) continue
                            latestByThread[tid] = (latest.getString(1) ?: "") to latest.getLong(2)
                        }
                    }
                } catch (_: Exception) {
                    batchOk = false
                }
                if (batchOk) {
                    // Fill any rare older threads missed by the 4000-row cap with an indexed LIMIT 1 query.
                    for ((tid, _) in threads) {
                        if (latestByThread.containsKey(tid)) continue
                        try {
                            context.contentResolver.query(
                                Telephony.Sms.CONTENT_URI,
                                arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.DATE),
                                "${Telephony.Sms.THREAD_ID} = ?",
                                arrayOf(tid),
                                "${Telephony.Sms.DATE} DESC LIMIT 1"
                            )?.use { single ->
                                if (single.moveToFirst()) {
                                    latestByThread[tid] = (single.getString(0) ?: "") to single.getLong(1)
                                }
                            }
                        } catch (_: Exception) {
                        }
                    }
                    for ((tid, snippet) in threads) {
                        val meta = latestByThread[tid]
                        arr.put(
                            JSONObject()
                                .put("threadId", tid)
                                .put("address", meta?.first ?: "")
                                .put("snippet", snippet)
                                .put("dateMs", meta?.second ?: 0L)
                        )
                    }
                    return arr
                }
            }
        } catch (_: Exception) {
        }
        var scanned = 0
        try {
            context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                arrayOf(Telephony.Sms.THREAD_ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
                null,
                null,
                Telephony.Sms.DATE + " DESC"
            )?.use { cursor ->
                while (cursor.moveToNext() && arr.length() < 40 && scanned < 4000) {
                    scanned++
                    val tid = cursor.getString(0) ?: continue
                    if (!seen.add(tid)) continue
                    arr.put(
                        JSONObject()
                            .put("threadId", tid)
                            .put("address", cursor.getString(1) ?: "")
                            .put("snippet", cursor.getString(2) ?: "")
                            .put("dateMs", cursor.getLong(3))
                    )
                }
            }
        } catch (_: Exception) {
        }
        return arr
    }

    fun readSmsMessages(context: Context, threadId: String): JSONArray {
        val arr = JSONArray()
        if (threadId.isBlank()) return arr
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) {
            return arr
        }
        val items = ArrayList<JSONObject>()
        try {
            context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                arrayOf(
                    Telephony.Sms._ID,
                    Telephony.Sms.ADDRESS,
                    Telephony.Sms.BODY,
                    Telephony.Sms.DATE,
                    Telephony.Sms.TYPE,
                ),
                "${Telephony.Sms.THREAD_ID} = ?",
                arrayOf(threadId),
                Telephony.Sms.DATE + " DESC"
            )?.use { cursor ->
                while (cursor.moveToNext() && items.size < 50) {
                    val type = cursor.getInt(4)
                    items.add(
                        JSONObject()
                            .put("id", cursor.getString(0) ?: "")
                            .put("address", cursor.getString(1) ?: "")
                            .put("body", cursor.getString(2) ?: "")
                            .put("dateMs", cursor.getLong(3))
                            .put("incoming", type == Telephony.Sms.MESSAGE_TYPE_INBOX)
                    )
                }
            }
        } catch (_: Exception) {
        }
        for (i in items.indices.reversed()) {
            arr.put(items[i])
        }
        return arr
    }

    fun readCalendarEvents(context: Context): JSONArray {
        val arr = JSONArray()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
            return arr
        }
        val now = System.currentTimeMillis()
        val startMs = now - 3_600_000L
        val endMs = now + 14L * 86_400_000L
        try {
            val uriBuilder = CalendarContract.Instances.CONTENT_URI.buildUpon()
            android.content.ContentUris.appendId(uriBuilder, startMs)
            android.content.ContentUris.appendId(uriBuilder, endMs)
            context.contentResolver.query(
                uriBuilder.build(),
                arrayOf(
                    CalendarContract.Instances.EVENT_ID,
                    CalendarContract.Instances.TITLE,
                    CalendarContract.Instances.EVENT_LOCATION,
                    CalendarContract.Instances.BEGIN,
                    CalendarContract.Instances.END,
                    CalendarContract.Instances.ALL_DAY,
                    CalendarContract.Instances.CALENDAR_DISPLAY_NAME,
                ),
                null,
                null,
                CalendarContract.Instances.BEGIN + " ASC"
            )?.use { cursor ->
                while (cursor.moveToNext() && arr.length() < 40) {
                    val title = cursor.getString(1)?.trim().orEmpty()
                    if (title.isEmpty()) continue
                    arr.put(
                        JSONObject()
                            .put("id", cursor.getString(0) ?: "")
                            .put("title", title)
                            .put("location", cursor.getString(2)?.trim().orEmpty())
                            .put("startMs", cursor.getLong(3))
                            .put("endMs", cursor.getLong(4))
                            .put("allDay", cursor.getInt(5) != 0)
                            .put("calendar", cursor.getString(6)?.trim().orEmpty())
                    )
                }
            }
        } catch (_: Exception) {
        }
        return arr
    }

    private const val FILE_LOCK_PREFS = "omalexy_file_lock"
    private const val PBKDF2_ITERATIONS = 100_000
    private const val PBKDF2_PREFIX = "pbkdf2:"

    private fun hashFilePasswordLegacySha256(saltHex: String, password: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(saltHex.toByteArray(Charsets.UTF_8))
        md.update(":".toByteArray(Charsets.UTF_8))
        md.update(password.toByteArray(Charsets.UTF_8))
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun hashFilePassword(saltHex: String, password: String, iterations: Int = PBKDF2_ITERATIONS): String {
        val spec = PBEKeySpec(password.toCharArray(), saltHex.toByteArray(Charsets.UTF_8), iterations, 256)
        val skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val derived = skf.generateSecret(spec).encoded
        spec.clearPassword()
        val hex = derived.joinToString("") { "%02x".format(it) }
        return "$PBKDF2_PREFIX$iterations:$hex"
    }

    fun isFilePasswordEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(FILE_LOCK_PREFS, Context.MODE_PRIVATE)
        return prefs.getBoolean("enabled", false) && !prefs.getString("hash", null).isNullOrEmpty()
    }

    /** Uses 100k PBKDF2-HMAC-SHA256 iterations; callers should invoke off the UI/RX thread when possible. */
    fun setFilePassword(context: Context, password: String) {
        val salt = ByteArray(16)
        SecureRandom().nextBytes(salt)
        val saltHex = salt.joinToString("") { "%02x".format(it) }
        val hash = hashFilePassword(saltHex, password)
        context.getSharedPreferences(FILE_LOCK_PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("enabled", true)
            .putString("salt", saltHex)
            .putString("hash", hash)
            .apply()
    }

    fun disableFilePassword(context: Context) {
        context.getSharedPreferences(FILE_LOCK_PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("enabled", false)
            .remove("salt")
            .remove("hash")
            .apply()
    }

    fun verifyFilePassword(context: Context, password: String): Boolean {
        val prefs = context.getSharedPreferences(FILE_LOCK_PREFS, Context.MODE_PRIVATE)
        val salt = prefs.getString("salt", null) ?: return false
        val expected = prefs.getString("hash", null) ?: return false
        if (expected.startsWith(PBKDF2_PREFIX)) {
            val parts = expected.split(":")
            if (parts.size != 3) return false
            val iterations = parts[1].toIntOrNull()?.coerceIn(10_000, 1_000_000) ?: return false
            val actual = hashFilePassword(salt, password, iterations)
            return MessageDigest.isEqual(actual.toByteArray(Charsets.UTF_8), expected.toByteArray(Charsets.UTF_8))
        }
        val legacyActual = hashFilePasswordLegacySha256(salt, password)
        val ok = MessageDigest.isEqual(legacyActual.toByteArray(Charsets.UTF_8), expected.toByteArray(Charsets.UTF_8))
        if (ok) {
            // Transparently upgrade legacy single-round SHA-256 hash to PBKDF2.
            val upgraded = hashFilePassword(salt, password)
            prefs.edit().putString("hash", upgraded).apply()
        }
        return ok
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

    fun lookupContactName(context: Context, phoneNumber: String): String {
        val clean = phoneNumber.trim()
        if (clean.isEmpty()) return ""
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return ""
        }
        return try {
            val uri = Uri.withAppendedPath(
                ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                Uri.encode(clean)
            )
            context.contentResolver.query(
                uri,
                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0).orEmpty() else ""
            }.orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    fun hasBluetoothConnectPermission(context: Context): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission")
    fun isBluetoothBonded(context: Context, macAddress: String): Boolean {
        if (macAddress.isBlank() || !hasBluetoothConnectPermission(context)) return false
        return try {
            val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter = bm?.adapter ?: return false
            adapter.bondedDevices?.any { it.address.equals(macAddress, ignoreCase = true) } == true
        } catch (_: Exception) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun startBluetoothBond(context: Context, macAddress: String): Pair<Boolean, String> {
        if (macAddress.isBlank()) return Pair(false, "Missing laptop Bluetooth address")
        if (!hasBluetoothConnectPermission(context)) {
            return Pair(false, "Allow Bluetooth permission in Omalexy first")
        }
        return try {
            val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter: BluetoothAdapter = bm?.adapter ?: return Pair(false, "Bluetooth unavailable on phone")
            if (!adapter.isEnabled) {
                return Pair(false, "Turn on Bluetooth on your phone")
            }
            if (adapter.bondedDevices?.any { it.address.equals(macAddress, ignoreCase = true) } == true) {
                return Pair(true, "Already paired with laptop Bluetooth")
            }
            val dev = adapter.getRemoteDevice(macAddress.uppercase())
            val started = dev.createBond()
            if (started) Pair(true, "Bluetooth pairing prompt sent")
            else Pair(false, "Open Bluetooth settings and pair with your laptop")
        } catch (e: Exception) {
            Pair(false, "Bluetooth pair failed: ${e.message}")
        }
    }

    @Suppress("DEPRECATION")
    fun routeCallAudioToBluetoothIfAvailable(context: Context) {
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val btSco = am.availableCommunicationDevices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                }
                if (btSco != null) {
                    am.setCommunicationDevice(btSco)
                }
            } else if (am.isBluetoothScoAvailableOffCall) {
                am.startBluetoothSco()
            }
        } catch (_: Exception) {
        }
    }

    @Suppress("DEPRECATION")
    fun transferCallAudioToPhone(context: Context) {
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                am.clearCommunicationDevice()
                val earpiece = am.availableCommunicationDevices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                }
                if (earpiece != null) {
                    am.setCommunicationDevice(earpiece)
                }
            } else {
                am.stopBluetoothSco()
                am.isBluetoothScoOn = false
            }
        } catch (_: Exception) {
        }
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    fun answerIncomingCall(context: Context): Pair<Boolean, String> {
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        val canAnswerCalls = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED

        val cellularState = try {
            tm?.callState
        } catch (_: Exception) {
            null
        }

        if (cellularState == TelephonyManager.CALL_STATE_RINGING && canAnswerCalls) {
            try {
                val telecom = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
                telecom.acceptRingingCall()
                routeCallAudioToBluetoothIfAvailable(context)
                return Pair(true, "Answered incoming call")
            } catch (_: Exception) {
            }
        }
        if (OmalexyNotificationListener.answerCallFromNotification()) {
            routeCallAudioToBluetoothIfAvailable(context)
            return Pair(true, "Answered call from notification")
        }
        if (canAnswerCalls && cellularState != TelephonyManager.CALL_STATE_IDLE) {
            return try {
                val telecom = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
                telecom.acceptRingingCall()
                routeCallAudioToBluetoothIfAvailable(context)
                Pair(true, "Answered incoming call")
            } catch (e: Exception) {
                Pair(false, "Unable to answer call: ${e.message}")
            }
        }
        return Pair(false, "Grant 'Answer Phone Calls' or 'Notification Access' in Omalexy on your phone")
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    fun endOrDeclineCall(context: Context): Pair<Boolean, String> {
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        val cellularActive = try {
            val st = tm?.callState
            st == TelephonyManager.CALL_STATE_RINGING || st == TelephonyManager.CALL_STATE_OFFHOOK
        } catch (_: Exception) {
            false
        }
        if (cellularActive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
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
        if (OmalexyNotificationListener.declineCallFromNotification()) {
            return Pair(true, "Declined call")
        }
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

    @SuppressLint("MissingPermission")
    fun placeOutgoingCall(context: Context, rawNumber: String): Pair<Boolean, String> {
        val clean = rawNumber.trim().filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
        if (clean.isEmpty()) {
            return Pair(false, "Enter a valid phone number")
        }
        val hasCallPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        if (!hasCallPerm) {
            return try {
                val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(clean)}")).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                context.startActivity(dialIntent)
                Pair(false, "Grant 'Phone Calls' permission in Omalexy to dial directly")
            } catch (_: Exception) {
                Pair(false, "Grant 'Phone Calls' permission in Omalexy on your phone")
            }
        }
        try {
            val telecom = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            telecom.placeCall(Uri.fromParts("tel", clean, null), Bundle())
            routeCallAudioToBluetoothIfAvailable(context)
            return Pair(true, "Calling $clean")
        } catch (_: Exception) {
        }
        return try {
            val callIntent = Intent(Intent.ACTION_CALL, Uri.parse("tel:${Uri.encode(clean)}")).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(callIntent)
            routeCallAudioToBluetoothIfAvailable(context)
            Pair(true, "Calling $clean")
        } catch (e: Exception) {
            Pair(false, "Unable to place call: ${e.message}")
        }
    }

    fun readContactsSummary(context: Context): JSONArray {
        val arr = JSONArray()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return arr
        }
        val seen = HashSet<String>()
        try {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                ),
                null,
                null,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
            )?.use { cursor ->
                while (cursor.moveToNext() && arr.length() < 150) {
                    val name = cursor.getString(0)?.trim().orEmpty()
                    val num = cursor.getString(1)?.trim().orEmpty()
                    if (num.isEmpty()) continue
                    val norm = num.filter { it.isDigit() || it == '+' }
                    if (norm.isEmpty() || !seen.add(norm)) continue
                    arr.put(
                        JSONObject()
                            .put("name", name.ifEmpty { num })
                            .put("number", num)
                    )
                }
            }
        } catch (_: Exception) {
        }
        return arr
    }
}
