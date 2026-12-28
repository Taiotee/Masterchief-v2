package com.masterchief.v2.auto

import android.app.usage.StorageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.media.MediaScannerConnection
import android.os.Process
import android.os.storage.StorageManager
import com.masterchief.v2.actions.Approvals
import com.masterchief.v2.docs.Duplicates
import com.masterchief.v2.phone.Capability
import com.masterchief.v2.phone.PhoneData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Works out where the phone's space has gone and what can safely be cleaned, so Cortana can give a
 * clear plan when storage runs low. Duplicates are removed at once (pre-approved by the user);
 * every other kind of clean-up goes on an approval card first.
 */
object StorageAdvisor {

    enum class Junk(val key: String, val label: String, val note: String) {
        THUMBNAILS("thumbnails", "Gallery thumbnails & viewed WhatsApp statuses", "safe — rebuilt automatically"),
        APKS("apks", "App installer files (.apk)", "the apps stay installed"),
        OLD_DOWNLOADS("old_downloads", "Downloads older than 3 months", "check the list"),
        OLD_SCREENSHOTS("old_screenshots", "Screenshots older than 3 months", "check the list"),
        WHATSAPP_SENT("whatsapp_sent", "WhatsApp “Sent” media", "copies of things you sent"),
        OLD_WHATSAPP("old_whatsapp", "WhatsApp photos, videos & voice notes older than 6 months", "check the list"),
        LARGE_VIDEOS("large_videos", "Very large videos (150 MB+)", "review one by one"),
        EMPTY_FOLDERS("empty_folders", "Empty folders", "safe"),
    }

    private class Analysis(val time: Long, val found: Map<Junk, List<File>>)

    @Volatile private var last: Analysis? = null
    private const val DAY = 86_400_000L
    private val VIDEO = setOf("mp4", "mkv", "mov", "3gp", "avi", "webm", "m4v")
    private val ALLOWED_HIDDEN = setOf(".thumbnails", ".statuses")

    fun freeBytes(): Long = Cards.free(Cards.phone)
    fun totalBytes(): Long = Cards.total(Cards.phone)

    fun summaryLine(): String {
        val free = freeBytes(); val total = totalBytes()
        return "${PhoneData.size(free)} free of ${PhoneData.size(total)} (${100 - (free * 100 / total.coerceAtLeast(1))}% used)" +
            Cards.cards().joinToString("") { "; memory card ${PhoneData.size(Cards.free(it))} free of ${PhoneData.size(Cards.total(it))}" }
    }

    fun isLow(): Boolean { val f = freeBytes(); return f < 3L * (1L shl 30) || f * 10 < totalBytes() }

    // ---------------------------------------------------------------- analysis

    suspend fun analyze(context: Context): String = withContext(Dispatchers.IO) {
        if (!Capability.FILES.granted(context)) return@withContext "NO ACCESS: All files permission is off (Systems → Permissions & startup → Phone Access)."
        val now = System.currentTimeMillis()
        val found = Junk.entries.associateWith { mutableListOf<File>() }
        val topFolders = HashMap<String, Long>()
        val dirs = mutableListOf<File>()

        for (root in Cards.roots()) root.walkTopDown()
            .onEnter { d ->
                val name = d.name.lowercase()
                val rel = rel(d).lowercase()
                val ok = d == root || ((!name.startsWith(".") || name in ALLOWED_HIDDEN) &&
                    rel != "android/data" && rel != "android/obb" && !rel.startsWith("android/data/") && !rel.startsWith("android/obb/"))
                if (ok && d != root && dirs.size < 20_000) dirs += d
                ok
            }
            .filter { it.isFile }
            .forEach { f ->
                val len = f.length()
                val rel = rel(f)
                val lower = rel.lowercase()
                val top = when {
                    lower.startsWith("android/media/") -> "Android/media/" + rel.split('/').getOrElse(2) { "" }
                    else -> rel.substringBefore('/', "(top level files)")
                }
                val place = if (Cards.onCard(f)) "Memory card/$top" else top
                topFolders[place] = (topFolders[place] ?: 0L) + len
                val age = now - f.lastModified()
                val ext = f.extension.lowercase()
                val inWhatsApp = "/whatsapp/media/" in "/$lower"
                when {
                    "/.thumbnails/" in "/$lower" || "/.statuses/" in "/$lower" -> found.getValue(Junk.THUMBNAILS) += f
                    ext == "apk" -> found.getValue(Junk.APKS) += f
                    inWhatsApp && "/sent/" in lower -> found.getValue(Junk.WHATSAPP_SENT) += f
                    lower.startsWith("download/") && age > 90 * DAY -> found.getValue(Junk.OLD_DOWNLOADS) += f
                    "/screenshots/" in "/$lower" && age > 90 * DAY -> found.getValue(Junk.OLD_SCREENSHOTS) += f
                    inWhatsApp && age > 180 * DAY && !f.name.startsWith(".") &&
                        Regex("whatsapp (images|video|audio|voice notes|animated gifs|stickers)").containsMatchIn(lower) -> found.getValue(Junk.OLD_WHATSAPP) += f
                }
                if (ext in VIDEO && len >= 150L * (1L shl 20) && "/.statuses/" !in "/$lower") found.getValue(Junk.LARGE_VIDEOS) += f
            }
        dirs.filter { it.listFiles()?.isEmpty() == true && !rel(it).lowercase().startsWith("android") }
            .forEach { found.getValue(Junk.EMPTY_FOLDERS) += it }
        // a big video that is also in another bucket stays only in that bucket
        val elsewhere = found.filterKeys { it != Junk.LARGE_VIDEOS }.values.flatten().toSet()
        found.getValue(Junk.LARGE_VIDEOS).removeAll { it in elsewhere }
        last = Analysis(now, found)

        val dups = runCatching { Duplicates.scan(context, null, 1024) }.getOrDefault(emptyList())
        val dupBytes = dups.sumOf { it.size * it.extra.size }
        val dupCount = dups.sumOf { it.extra.size }

        val sb = StringBuilder("STORAGE: ${summaryLine()}" + (if (isLow()) " — RUNNING LOW" else "") + "\n\nCAN BE CLEANED (key: what — size):\n")
        sb.append("• duplicates: $dupCount exact duplicate copies — ${PhoneData.size(dupBytes)} (pre-approved: delete_duplicates removes them at once; also removed automatically)\n")
        var total = dupBytes
        for (j in Junk.entries) {
            val list = found.getValue(j)
            if (list.isEmpty()) continue
            val size = list.sumOf { it.length() }
            total += size
            sb.append("• ${j.key}: ${j.label} — ${list.size} ${if (j == Junk.EMPTY_FOLDERS) "folders" else "files"}, ${PhoneData.size(size)} (${j.note})")
            if (j == Junk.LARGE_VIDEOS || j == Junk.APKS) {
                sb.append(": ").append(list.sortedByDescending { it.length() }.take(6).joinToString(", ") { "${Cards.show(it)} ${PhoneData.size(it.length())}" })
            }
            sb.append('\n')
        }
        sb.append("Up to ${PhoneData.size(total)} could be freed in total.\n")
        val onCard = found.values.flatten().filter { Cards.onCard(it) }.sumOf { it.length() } + dups.filter { Cards.onCard(it.keep) }.sumOf { it.size * it.extra.size }
        if (onCard > 0) sb.append("${PhoneData.size(onCard)} of that is on the memory card, which makes no room on the phone itself.\n")
        runCatching {
            val sc = SmartClean.status.value
            sb.append("Smart clean is ${if (SmartClean.enabled(context)) "ON — it already clears junk and probably-useless files by itself (smart_clean)" else "OFF"}; " +
                "Spartan Bin holds ${sc.binCount} files, ${PhoneData.size(sc.binBytes)} (spartan_bin).\n")
        }

        sb.append("\nBIGGEST FOLDERS:\n")
        topFolders.entries.sortedByDescending { it.value }.take(10).forEach { sb.append("• ${it.key}: ${PhoneData.size(it.value)}\n") }

        appSizes(context)?.let { sb.append("\n").append(it) }
        sb.append("\n(clean_storage deletes chosen keys after the user approves; app caches are cleared from the app's settings page — open_app_info.)")
        sb.toString()
    }

    /** Largest apps and app caches (needs App usage access). */
    private fun appSizes(context: Context): String? {
        if (!Capability.USAGE.granted(context)) return "APPS: grant “App usage” in Phone Access to see which apps use the most space."
        return runCatching {
            val ssm = context.getSystemService(StorageStatsManager::class.java)
            val pm = context.packageManager
            val user = Process.myUserHandle()
            val rows = pm.getInstalledApplications(0)
                .filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 || it.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0 }
                .mapNotNull { ai ->
                    runCatching {
                        val st = ssm.queryStatsForPackage(StorageManager.UUID_DEFAULT, ai.packageName, user)
                        Triple(pm.getApplicationLabel(ai).toString(), st.appBytes + st.dataBytes, st.cacheBytes)
                    }.getOrNull()
                }
            val sb = StringBuilder("LARGEST APPS (app + data):\n")
            rows.sortedByDescending { it.second }.take(8).forEach { sb.append("• ${it.first}: ${PhoneData.size(it.second)} (cache ${PhoneData.size(it.third)})\n") }
            val caches = rows.filter { it.third > 30L * (1L shl 20) }.sortedByDescending { it.third }.take(8)
            if (caches.isNotEmpty()) {
                sb.append("BIG APP CACHES (safe to clear; the app rebuilds them): ")
                sb.append(caches.joinToString(", ") { "${it.first} ${PhoneData.size(it.third)}" }).append('\n')
            }
            sb.toString()
        }.getOrNull()
    }

    // ---------------------------------------------------------------- cleaning

    suspend fun clean(context: Context, keys: List<String>): String {
        if (!Capability.FILES.granted(context)) return "NO ACCESS: All files permission is off (Systems → Permissions & startup → Phone Access)."
        val wanted = keys.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        val out = StringBuilder()
        if ("duplicates" in wanted) out.append(Duplicates.clean(context, null, 1024)).append("\n")
        val kinds = Junk.entries.filter { it.key in wanted }
        if (kinds.isEmpty()) return out.toString().ifBlank { "Nothing chosen. Use the keys from analyze_storage, e.g. apks, thumbnails, whatsapp_sent." }.trim()
        if (last == null || System.currentTimeMillis() - last!!.time > 30 * 60_000L) analyze(context)
        val a = last ?: return "Couldn't analyse storage."
        val chosen = kinds.associateWith { a.found.getValue(it).toList() }.filterValues { it.isNotEmpty() }
        if (chosen.isEmpty()) return (out.toString() + "Nothing to clean in " + kinds.joinToString { it.label } + ".").trim()
        val total = chosen.values.flatten().sumOf { it.length() }
        val body = chosen.entries.joinToString("\n") { (j, l) ->
            "• ${j.label}: ${l.size} ${if (j == Junk.EMPTY_FOLDERS) "folders" else "files"}, ${PhoneData.size(l.sumOf { it.length() })}" +
                if (j in setOf(Junk.LARGE_VIDEOS, Junk.APKS, Junk.OLD_DOWNLOADS)) "\n   " + l.sortedByDescending { it.length() }.take(5).joinToString("\n   ") { it.name + if (Cards.onCard(it)) " (memory card)" else "" } +
                    (if (l.size > 5) "\n   …and ${l.size - 5} more" else "") else ""
        } + "\n\nPermanent — frees about ${PhoneData.size(total)}" +
            (chosen.values.flatten().filter { Cards.onCard(it) }.sumOf { it.length() }.takeIf { it > 0 }?.let { ", ${PhoneData.size(it)} of it on the memory card" } ?: "") + "."
        Approvals.request(context, "DELETE", "Free up ${PhoneData.size(total)}", body) { delete(context, chosen) }
        out.append("WAITING FOR APPROVAL — the clean-up plan (${PhoneData.size(total)}) is on an approval card; nothing is deleted until the user taps Delete.")
        return out.toString().trim()
    }

    private suspend fun delete(context: Context, chosen: Map<Junk, List<File>>): String = withContext(Dispatchers.IO) {
        val gone = mutableListOf<String>()
        var freed = 0L
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
        for ((j, list) in chosen) for (f in list) {
            if (j == Junk.EMPTY_FOLDERS) { if (f.isDirectory && f.listFiles()?.isEmpty() == true && f.delete()) gone += f.path; continue }
            val len = f.length()
            if (f.isFile && f.delete()) { gone += f.path; freed += len }
        }
        if (gone.isNotEmpty()) {
            Duplicates.logFile(context).appendText(gone.joinToString("") { "$stamp  cleaned $it  (approved by user)\n" })
            MediaScannerConnection.scanFile(context, gone.toTypedArray(), null, null)
        }
        last = null
        "Cleaned ${gone.size} items and freed ${PhoneData.size(freed)}. Storage now: ${summaryLine()}."
    }

    fun openAppInfo(context: Context, name: String): String {
        val app = com.masterchief.v2.phone.Apps.find(context, name) ?: return "No installed app called \"$name\"."
        context.startActivity(
            Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${app.pkg}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        return "Opened ${app.label}'s app info. Storage & cache → Clear cache frees space safely (Clear data would log the user out)."
    }

    // ---------------------------------------------------------------- low-space warning

    fun checkLow(context: Context) {
        if (!isLow()) return
        val p = context.getSharedPreferences("storage_advisor", 0)
        if (System.currentTimeMillis() - p.getLong("warned", 0) < 20 * 3_600_000L) return
        p.edit().putLong("warned", System.currentTimeMillis()).apply()
        Duplicates.notifyCleaned(
            context, "Storage running low",
            "Only ${PhoneData.size(freeBytes())} free. Open Spartan OS and say “Cortana, free up space” — she'll show what can be cleaned."
        )
    }

    private fun rel(f: File) = Cards.rel(f)
}
