package com.masterchief.v2.docs

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.masterchief.v2.MainActivity
import com.masterchief.v2.R
import com.masterchief.v2.auto.Cards
import com.masterchief.v2.phone.Capability
import com.masterchief.v2.phone.PhoneData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Finds files that are byte-for-byte identical and removes the extra copies, keeping the best one
 * (the original in Camera/Pictures/Documents rather than a "(1)" copy in Download or WhatsApp).
 * Only user content (photos, videos, audio, documents, archives, APKs) is touched — never app data,
 * hidden folders or system files. A memory card is checked too, but by itself: the same file on the phone and on the
 * card is the user's backup, and both are kept. Deletion is permanent, as the user asked; every removal is logged.
 */
object Duplicates {

    data class Status(
        val running: Boolean = false,
        val scanned: Int = 0,
        val lastRun: Long = 0,
        val lastRemoved: Int = 0,
        val lastFreed: Long = 0,
        val totalRemoved: Int = 0,
        val totalFreed: Long = 0,
        val error: String? = null,
        val testResult: String = "",
        val testTime: Long = 0,
    )

    class Group(val keep: File, val extra: List<File>, val size: Long)

    private const val PREFS = "duplicates"
    private const val MAX_FILES = 150_000
    private val lock = Mutex()

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status

    private val CONTENT = setOf(
        "jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp", "dng",
        "mp4", "mkv", "mov", "3gp", "avi", "webm", "m4v",
        "mp3", "m4a", "aac", "wav", "ogg", "opus", "flac", "amr",
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "rtf", "odt", "ods", "odp", "csv", "epub",
        "zip", "rar", "7z", "apk",
    )

    private val root get() = Cards.phone

    fun autoEnabled(context: Context) = context.getSharedPreferences(PREFS, 0).getBoolean("auto", true)
    fun setAuto(context: Context, on: Boolean) = context.getSharedPreferences(PREFS, 0).edit().putBoolean("auto", on).apply()

    fun refresh(context: Context) {
        val p = context.getSharedPreferences(PREFS, 0)
        if (_status.value.running) return
        _status.value = Status(
            lastRun = p.getLong("last", 0), lastRemoved = p.getInt("lastRemoved", 0), lastFreed = p.getLong("lastFreed", 0),
            totalRemoved = p.getInt("totalRemoved", 0), totalFreed = p.getLong("totalFreed", 0),
            testResult = p.getString("testResult", "").orEmpty(), testTime = p.getLong("testTime", 0),
        )
    }

    fun logFile(context: Context) = File(context.filesDir, "duplicates-removed.log")

    // ---------------------------------------------------------------- scanning

    /** Every set of identical files under [folder] (or all storage), biggest wasted space first. */
    suspend fun scan(context: Context, folder: String? = null, minBytes: Long = 1024): List<Group> = withContext(Dispatchers.IO) {
        val starts = if (folder.isNullOrBlank()) Cards.roots() else resolveFolders(folder)
        var seen = 0
        val found = starts.map { start -> mutableListOf<File>().also { out -> start.walkTopDown()
            .onEnter { d -> !d.name.startsWith(".") && !isPrivate(d) }
            .filter { it.isFile }
            .forEach { f ->
                if (seen >= MAX_FILES) return@forEach
                if (f.name.startsWith(".") || f.extension.lowercase() !in CONTENT) return@forEach
                val len = f.length()
                if (len < minBytes) return@forEach
                out += f
                seen++
                if (seen % 500 == 0) _status.value = _status.value.copy(scanned = seen)
            } } }
        _status.value = _status.value.copy(scanned = seen)
        groups(found)
    }

    /** Identical files within each storage in [found]. Never across them: a copy on the memory card is a backup. */
    internal fun groups(found: List<List<File>>): List<Group> {
        val groups = mutableListOf<Group>()
        for (storage in found) for ((size, files) in storage.groupBy { it.length() }) {
            if (files.size < 2) continue
            // cheap check first (start + end of the file), then a full fingerprint to be certain
            val byQuick = files.groupBy { runCatching { quickHash(it) }.getOrNull() }.filterKeys { it != null }
            for (sameQuick in byQuick.values) {
                if (sameQuick.size < 2) continue
                val byFull = sameQuick.groupBy { runCatching { fullHash(it) }.getOrNull() }.filterKeys { it != null }
                for (same in byFull.values) {
                    if (same.size < 2) continue
                    val keep = same.maxWith(compareBy<File> { score(it) }.thenBy { -it.lastModified() }.thenBy { -it.path.length })
                    groups += Group(keep, same - keep, size)
                }
            }
        }
        return groups.sortedByDescending { it.size * it.extra.size }
    }

    private fun isPrivate(d: File): Boolean {
        val rel = Cards.rel(d).lowercase()
        return rel == "android/data" || rel == "android/obb" || rel.startsWith("android/data/") || rel.startsWith("android/obb/") ||
            rel.contains("/cache") || rel.endsWith("thumbnails")
    }

    /** The folder called [name], on the phone and on the memory card if both have one. */
    private fun resolveFolders(name: String): List<File> {
        val roots = Cards.roots()
        File(name.trim()).takeIf { it.isAbsolute && it.isDirectory && Cards.rootOf(it.path, roots) != null }?.let { return listOf(it) }
        return roots.mapNotNull { resolveIn(it, name) }
    }

    private fun resolveIn(root: File, name: String): File? {
        val n = name.trim().trim('/')
        File(root, n).takeIf { it.isDirectory }?.let { return it }
        // a bare folder name such as "Download" or "WhatsApp"
        return root.listFiles()?.firstOrNull { it.isDirectory && it.name.equals(n, true) }
            ?: File(root, "Android/media").walkTopDown().maxDepth(3).firstOrNull { it.isDirectory && it.name.equals(n, true) }
    }

    /** Higher = better copy to keep. */
    private fun score(f: File): Int {
        val p = f.path.lowercase()
        var s = 0
        if ("/dcim/" in p) s += 50
        if ("/pictures/" in p || "/documents/" in p || "/music/" in p || "/movies/" in p) s += 30
        if ("/download" in p) s -= 10
        if ("/whatsapp" in p || "/telegram" in p || "/bluetooth" in p) s -= 20
        if ("/sent/" in p) s -= 30
        if (Regex("""\(\d+\)|[ _-]copy\b""").containsMatchIn(f.name.lowercase())) s -= 40
        return s
    }

    private fun quickHash(f: File): String {
        val md = MessageDigest.getInstance("MD5")
        RandomAccessFile(f, "r").use { r ->
            val buf = ByteArray(64 * 1024)
            val n = r.read(buf); if (n > 0) md.update(buf, 0, n)
            if (r.length() > buf.size * 2) {
                r.seek(r.length() - buf.size)
                val m = r.read(buf); if (m > 0) md.update(buf, 0, m)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun fullHash(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().buffered(256 * 1024).use { input ->
            val buf = ByteArray(256 * 1024)
            while (true) { val n = input.read(buf); if (n <= 0) break; md.update(buf, 0, n) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    // ---------------------------------------------------------------- tools

    /** Report only — nothing is deleted. */
    suspend fun find(context: Context, folder: String?, minBytes: Long): String {
        if (!Capability.FILES.granted(context)) return "NO ACCESS: All files permission is off (Systems → Permissions & startup → Phone Access)."
        if (!lock.tryLock()) return "A duplicate scan is already running — try again in a minute."
        return try {
            _status.value = _status.value.copy(running = true, scanned = 0, error = null)
            val groups = scan(context, folder, minBytes)
            if (groups.isEmpty()) return "No duplicate files found${folder?.let { " in $it" } ?: ""}. (${_status.value.scanned} files checked)"
            val wasted = groups.sumOf { it.size * it.extra.size }
            val copies = groups.sumOf { it.extra.size }
            val sb = StringBuilder("DUPLICATES: $copies extra copies in ${groups.size} sets, ${PhoneData.size(wasted)} that can be freed. " +
                "(${_status.value.scanned} files checked; files are only counted as duplicates if they are byte-for-byte identical)\n")
            groups.take(15).forEach { g ->
                sb.append("\n• ${g.keep.name} (${PhoneData.size(g.size)}) — keep ${rel(g.keep)}; remove ")
                sb.append(g.extra.joinToString(", ") { rel(it) })
            }
            if (groups.size > 15) sb.append("\n… and ${groups.size - 15} more sets.")
            sb.toString()
        } finally {
            refresh(context); _status.value = _status.value.copy(running = false)
            lock.unlock()
        }
    }

    /** Deletes every extra copy, keeping one of each. Permanent. */
    suspend fun clean(context: Context, folder: String?, minBytes: Long, auto: Boolean = false, record: Boolean = true): String {
        if (!Capability.FILES.granted(context)) return "NO ACCESS: All files permission is off (Systems → Permissions & startup → Phone Access)."
        if (!lock.tryLock()) return "A duplicate scan is already running — try again in a minute."
        try {
            _status.value = _status.value.copy(running = true, scanned = 0, error = null)
            val groups = scan(context, folder, minBytes)
            val removed = mutableListOf<String>()
            var freed = 0L
            var failed = 0
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
            val log = StringBuilder()
            withContext(Dispatchers.IO) {
                for (g in groups) {
                    if (!g.keep.isFile || g.keep.length() != g.size) continue  // never remove the last copy
                    for (f in g.extra) {
                        if (f.isFile && f.length() == g.size && f.delete()) {
                            removed += f.path; freed += g.size
                            log.append("$stamp  removed ${f.path}  (same as ${g.keep.path})\n")
                        } else failed++
                    }
                }
                if (log.isNotEmpty()) logFile(context).appendText(log.toString())
            }
            if (removed.isNotEmpty()) MediaScannerConnection.scanFile(context, removed.toTypedArray(), null, null)

            val p = context.getSharedPreferences(PREFS, 0)
            if (record) p.edit().putLong("last", System.currentTimeMillis()).putInt("lastRemoved", removed.size).putLong("lastFreed", freed)
                .putInt("totalRemoved", p.getInt("totalRemoved", 0) + removed.size)
                .putLong("totalFreed", p.getLong("totalFreed", 0) + freed).apply()
            if (freed > 0) runCatching { com.masterchief.v2.extras.Medals.add(context, "clean_sweep", (freed / 1_048_576L).toInt().coerceAtLeast(1)) }

            val summary = if (removed.isEmpty()) "No duplicate files found${folder?.let { " in $it" } ?: ""} — nothing removed. (${_status.value.scanned} files checked)"
            else "Removed ${removed.size} duplicate files and freed ${PhoneData.size(freed)}. One copy of each was kept." +
                (if (failed > 0) " $failed couldn't be removed." else "") +
                "\nExamples: " + removed.take(8).joinToString(", ") { rel(File(it)) }
            if (!auto && removed.isNotEmpty()) runCatching { com.masterchief.v2.SpartanApp.instance.sounds.play(com.masterchief.v2.sound.Sfx.CLEAN) }
            if (auto && removed.isNotEmpty()) notifyCleaned(context, "Duplicates removed", "${removed.size} duplicate files removed · ${PhoneData.size(freed)} freed")
            return summary
        } catch (e: Exception) {
            _status.value = _status.value.copy(error = e.message)
            return "Duplicate clean-up failed: ${e.message}"
        } finally {
            refresh(context); _status.value = _status.value.copy(running = false)
            lock.unlock()
        }
    }

    /** Deletes specific files the user approved (used for anything that isn't a duplicate). */
    fun deleteFiles(context: Context, files: List<File>): String {
        val gone = mutableListOf<String>()
        var freed = 0L
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
        for (f in files) {
            val len = f.length()
            if (f.isFile && f.delete()) { gone += f.path; freed += len }
        }
        if (gone.isNotEmpty()) {
            logFile(context).appendText(gone.joinToString("") { "$stamp  deleted $it  (approved by user)\n" })
            MediaScannerConnection.scanFile(context, gone.toTypedArray(), null, null)
        }
        return if (gone.size == files.size) "Deleted ${gone.size} file(s), freed ${PhoneData.size(freed)}."
        else "Deleted ${gone.size} of ${files.size} file(s); the rest couldn't be removed."
    }

    private fun rel(f: File) = Cards.show(f)

    fun notifyCleaned(context: Context, title: String, text: String) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = context.getSystemService(NotificationManager::class.java)
        val ch = com.masterchief.v2.sound.Tones.channel(context, "spartan_cleanup", "Spartan OS updates", NotificationManager.IMPORTANCE_DEFAULT, com.masterchief.v2.sound.Sfx.CLEAN)
        val open = PendingIntent.getActivity(
            context, 7900, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        nm.notify(
            7900,
            NotificationCompat.Builder(context, ch)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(open).setAutoCancel(true).build()
        )
    }

    // ---------------------------------------------------------------- self-test

    /**
     * Proves the clean-up really works: makes a test folder with an original, two exact copies and a
     * same-size file with different content, runs the real clean-up on it, checks that exactly the
     * two copies went, then removes the test folder. Nothing outside the test folder is touched.
     */
    suspend fun selfTest(context: Context, via: String): String = withContext(Dispatchers.IO) {
        val result = runCatching {
            if (!Capability.FILES.granted(context)) return@runCatching "FAILED ✗ — All files access is off, so clean-up can't run. Grant it in Systems → Permissions & startup → Phone Access."
            val dir = File(root, "Download/SpartanOS clean-up test")
            dir.deleteRecursively(); File(dir, "sub").mkdirs()
            val bytes = ByteArray(48 * 1024).also { java.util.Random().nextBytes(it) }
            val other = bytes.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
            val original = File(dir, "photo.jpg").apply { writeBytes(bytes); setLastModified(System.currentTimeMillis() - 86_400_000L) }
            val copy1 = File(dir, "photo (1).jpg").apply { writeBytes(bytes) }
            val copy2 = File(dir, "sub/photo copy.jpg").apply { writeBytes(bytes) }
            val different = File(dir, "lookalike.jpg").apply { writeBytes(other) }
            val report = clean(context, dir.path, 1024, record = false)
            if (report.startsWith("A duplicate scan is already running")) {
                dir.deleteRecursively()
                return@runCatching "BUSY — a clean-up is running right now; test again in a minute."
            }
            val checks = listOf(
                "original kept" to original.isFile,
                "copy “photo (1).jpg” removed" to !copy1.exists(),
                "copy in sub-folder removed" to !copy2.exists(),
                "look-alike (different content) kept" to different.isFile,
            )
            dir.deleteRecursively()
            val ok = checks.all { it.second }
            (if (ok) "PASSED ✓" else "FAILED ✗") + " — " + checks.joinToString("; ") { (if (it.second) "✓ " else "✗ ") + it.first } +
                (if (!ok) "\nEngine said: $report" else "")
        }.getOrElse { "FAILED ✗ — ${it.message}" }
        val now = System.currentTimeMillis()
        context.getSharedPreferences(PREFS, 0).edit().putString("testResult", "$result (run $via)").putLong("testTime", now).apply()
        refresh(context)
        result
    }
}
