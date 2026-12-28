package com.masterchief.v2.auto

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.os.BatteryManager
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.masterchief.v2.MainActivity
import com.masterchief.v2.R
import com.masterchief.v2.docs.PhotoIndex
import com.masterchief.v2.phone.Capability
import com.masterchief.v2.phone.PhoneData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Smart clean: recognises useless files by itself and clears them without asking.
 *
 *  - Certain junk (gallery thumbnails, viewed WhatsApp statuses, installers for apps already installed,
 *    unfinished downloads, empty folders) is deleted for good.
 *  - Things that are *probably* useless (near-identical burst shots, black/blurry accidental photos,
 *    old one-time-code / delivery / ticket / payment screenshots, forwarded greeting images, old
 *    WhatsApp GIFs) go to the Spartan Bin and are only deleted after [KEEP_DAYS] days, so a mistake
 *    can always be undone. If the user restores 3 of one kind, that kind is switched off.
 *  - Never touched: documents, favourites, protected folders, anything the user restored.
 *
 * A memory card is cleaned the same way. Its files go to a bin on the card itself, protected folders are protected there
 * too, and a photo on the card is never compared with one on the phone: it may be the user's backup.
 *
 * Everything is analysed on the phone (sharpness, a picture fingerprint, on-device text reading); no
 * photo leaves the phone.
 */
object SmartClean {

    enum class Kind(val label: String) {
        BURST("Near-identical burst shots (sharpest kept)"),
        DARK("Black, blank or pocket shots"),
        BLURRY("Very blurry photos"),
        OTP("One-time-code screenshots (3+ days old)"),
        DELIVERY("Delivery & order-tracking screenshots (30+ days)"),
        TICKET("Ticket & boarding-pass screenshots (60+ days)"),
        RECEIPT("Payment screenshots (90+ days)"),
        GREETING("Forwarded greeting images on WhatsApp (14+ days)"),
        GIF("WhatsApp GIFs received (30+ days)"),
    }

    data class BinItem(val id: String, val original: String, val stored: String, val size: Long, val kind: String, val reason: String, val time: Long)

    data class Status(
        val running: Boolean = false,
        val step: String = "",
        val lastRun: Long = 0,
        val lastSummary: String = "",
        val binCount: Int = 0,
        val binBytes: Long = 0,
        val totalDeleted: Int = 0,
        val totalFreed: Long = 0,
        val note: String = "",
    )

    const val KEEP_DAYS = 30
    private const val DAY = 86_400_000L
    private const val PREFS = "smart_clean"
    private const val ANALYSE_PER_RUN = 1200
    private const val OCR_PER_RUN = 250
    private const val BURST_GAP = 10_000L        // shots this close together count as one burst
    private const val SAME_PICTURE = 8           // fingerprint bits that may differ (different scenes differ by 17+)
    private const val RESTORES_TO_LEARN = 3

    private val lock = Mutex()
    private val binLock = Any()
    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    private fun p(c: Context) = c.getSharedPreferences(PREFS, 0)
    private fun rel(f: File) = Cards.rel(f)

    // ---------------------------------------------------------------- settings

    fun enabled(c: Context) = p(c).getBoolean("on", true)
    fun setEnabled(c: Context, v: Boolean) = p(c).edit().putBoolean("on", v).apply()

    fun kindOn(c: Context, k: Kind) = k.name !in p(c).getStringSet("kindsOff", emptySet())!!
    fun setKind(c: Context, k: Kind, on: Boolean) {
        val s = p(c).getStringSet("kindsOff", emptySet())!!.toMutableSet()
        if (on) s.remove(k.name) else s.add(k.name)
        p(c).edit().putStringSet("kindsOff", s).putInt("restored_${k.name}", 0).apply()
        refresh(c)
    }

    fun protectedFolders(c: Context): List<String> = p(c).getStringSet("protected", emptySet())!!.sorted()

    /** Adds (or removes) a folder Smart clean must never touch. */
    fun protect(c: Context, folder: String, on: Boolean = true): String {
        val clean = Cards.rel(File(folder.trim().removePrefix("Memory card/")))
        if (clean.isBlank()) return "Which folder?"
        val set = p(c).getStringSet("protected", emptySet())!!.toMutableSet()
        if (!on) {
            val hit = set.firstOrNull { it.equals(clean, ignoreCase = true) } ?: return "“$clean” isn't protected."
            set.remove(hit); p(c).edit().putStringSet("protected", set).apply()
            return "“$hit” is no longer protected."
        }
        val roots = Cards.roots()
        val dir = roots.map { File(it, clean) }.firstOrNull { it.isDirectory }
            ?: roots.firstNotNullOfOrNull { root ->
                root.walkTopDown().maxDepth(4).onEnter { !it.name.startsWith(".") && rel(it).lowercase() != "android/data" }
                    .firstOrNull { it != root && it.isDirectory && it.name.equals(clean.substringAfterLast('/'), ignoreCase = true) }
            }
            ?: return "I couldn't find a folder called “$clean”."
        set.add(rel(dir)); p(c).edit().putStringSet("protected", set).apply()
        return "Protected “${rel(dir)}” — Smart clean will never touch anything in it, on the phone or on a memory card."
    }

    private fun isProtected(c: Context, f: File, prot: List<String> = protectedFolders(c)) = CardRules.isProtected(rel(f), prot)

    private fun kept(c: Context): Set<String> = p(c).getStringSet("kept", emptySet())!!
    private fun addKept(c: Context, paths: Collection<String>) {
        if (paths.isEmpty()) return
        val s = kept(c).toMutableSet().apply { addAll(paths) }
        p(c).edit().putStringSet("kept", if (s.size > 3000) s.toList().takeLast(3000).toSet() else s).apply()
    }

    // ---------------------------------------------------------------- the bin

    /** Each storage has its own bin, so nothing is copied from the card to the phone. */
    private fun binDir(root: File): File = File(root, ".SpartanBin").apply {
        mkdirs()
        File(this, ".nomedia").let { if (!it.exists()) runCatching { it.createNewFile() } }
    }

    private fun binFile(c: Context) = File(c.filesDir, "spartan-bin.json")

    private fun readBin(c: Context): MutableList<BinItem> = runCatching {
        val a = JSONArray(binFile(c).readText())
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            BinItem(o.getString("id"), o.getString("original"), o.getString("stored"), o.getLong("size"), o.optString("kind"), o.optString("reason"), o.getLong("time"))
        }.toMutableList()
    }.getOrElse { mutableListOf() }

    private fun writeBin(c: Context, list: List<BinItem>) {
        val a = JSONArray()
        list.forEach {
            a.put(JSONObject().put("id", it.id).put("original", it.original).put("stored", it.stored).put("size", it.size)
                .put("kind", it.kind).put("reason", it.reason).put("time", it.time))
        }
        val tmp = File(c.filesDir, "spartan-bin.json.tmp")
        tmp.writeText(a.toString())
        if (!tmp.renameTo(binFile(c))) { binFile(c).writeText(a.toString()); tmp.delete() }
    }

    fun bin(c: Context): List<BinItem> = synchronized(binLock) { readBin(c) }.sortedByDescending { it.time }

    private fun moveToBin(f: File, kind: Kind, reason: String): BinItem? {
        if (!f.isFile) return null
        val root = Cards.rootOf(f.path) ?: return null
        val id = UUID.randomUUID().toString().replace("-", "").take(12)
        val dest = File(binDir(root), "${id}_${f.name}")
        val size = f.length()
        val moved = f.renameTo(dest) || runCatching {
            f.copyTo(dest)
            if (f.delete()) true else { dest.delete(); false }
        }.getOrDefault(false)
        return if (moved) BinItem(id, f.path, dest.path, size, kind.name, reason, System.currentTimeMillis()) else null
    }

    /** Puts files back where they were. [ids] null = everything. Restored files are never binned again. */
    fun restore(c: Context, ids: Collection<String>?): String {
        val result = synchronized(binLock) {
            val list = readBin(c)
            val chosen = if (ids == null) list.toList() else list.filter { it.id in ids }
            if (chosen.isEmpty()) return "Nothing to restore."
            val back = mutableListOf<String>()
            var failed = 0
            var away = 0
            val roots = Cards.roots()
            val learned = mutableListOf<String>()
            for (item in chosen) {
                val src = File(item.stored)
                if (Cards.rootOf(item.stored, roots) == null) { away++; continue }     // on a card that isn't in: keep it listed
                if (!src.isFile) { list.remove(item); failed++; continue }
                var target = File(item.original)
                target.parentFile?.mkdirs()
                if (target.exists()) target = File(target.parentFile, target.nameWithoutExtension + " (restored)" + (if (target.extension.isNotEmpty()) "." + target.extension else ""))
                val ok = src.renameTo(target) || runCatching { src.copyTo(target); src.delete(); true }.getOrDefault(false)
                if (!ok) { failed++; continue }
                back += target.path
                list.remove(item)
                // learn: if the user keeps restoring one kind, that kind clearly isn't useless to them
                if (ids != null) runCatching {
                    val k = Kind.valueOf(item.kind)
                    val n = p(c).getInt("restored_${k.name}", 0) + 1
                    p(c).edit().putInt("restored_${k.name}", n).apply()
                    if (n >= RESTORES_TO_LEARN && kindOn(c, k)) {
                        setKind(c, k, false)
                        learned += k.label
                    }
                }
            }
            writeBin(c, list)
            if (back.isNotEmpty()) MediaScannerConnection.scanFile(c, back.toTypedArray(), null, null)
            addKept(c, back + chosen.filter { it !in list }.map { it.original })
            if (learned.isNotEmpty()) p(c).edit().putString("note", "Switched off “${learned.joinToString("”, “")}” because you restored $RESTORES_TO_LEARN of them.").apply()
            "Restored ${back.size} file(s) to where they were." +
                (if (failed > 0) " $failed couldn't be restored." else "") +
                (if (away > 0) " $away are on a memory card that isn't in the phone; put it back and try again." else "") +
                (if (learned.isNotEmpty()) " I've stopped clearing: ${learned.joinToString(", ")} — you clearly want those." else "")
        }
        refresh(c)
        return result
    }

    /** Deletes bin items for good: everything, or only what's older than [olderThanDays]. */
    fun emptyBin(c: Context, olderThanDays: Int? = null): String {
        val r = synchronized(binLock) {
            val list = readBin(c)
            val cutoff = olderThanDays?.let { System.currentTimeMillis() - it * DAY }
            val roots = Cards.roots()
            // files on a card that isn't in the phone stay listed until it's back
            val gone = list.filter { (cutoff == null || it.time < cutoff) && Cards.rootOf(it.stored, roots) != null }
            var freed = 0L
            gone.forEach { val f = File(it.stored); val len = f.length(); if (!f.exists() || f.delete()) freed += len }
            list.removeAll(gone.toSet())
            writeBin(c, list)
            // stray files nobody refers to any more
            val known = list.map { it.stored }.toSet()
            roots.map { File(it, ".SpartanBin") }.forEach { dir ->
                dir.listFiles()?.forEach { f ->
                    if (f.isFile && f.name != ".nomedia" && f.path !in known && (cutoff == null || f.lastModified() < cutoff)) f.delete()
                }
            }
            gone.size to freed
        }
        refresh(c)
        return if (r.first == 0) "The bin had nothing to delete." else "Deleted ${r.first} file(s) from the Spartan Bin for good, freeing ${PhoneData.size(r.second)}."
    }

    fun refresh(c: Context) {
        val items = bin(c)
        val pr = p(c)
        _status.value = _status.value.copy(
            lastRun = pr.getLong("last", 0), lastSummary = pr.getString("lastSummary", "").orEmpty(),
            binCount = items.size, binBytes = items.sumOf { it.size },
            totalDeleted = pr.getInt("totalDeleted", 0), totalFreed = pr.getLong("totalFreed", 0),
            note = pr.getString("note", "").orEmpty(),
        )
    }

    // ---------------------------------------------------------------- the run

    private fun step(s: String) { _status.value = _status.value.copy(step = s) }

    private fun batteryOk(c: Context): Boolean = runCatching {
        val bm = c.getSystemService(BatteryManager::class.java)
        bm.isCharging || bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) >= 30
    }.getOrDefault(true)

    /** Runs the whole smart clean. [manual] = the user asked (runs even when switched off or the battery is lowish). */
    suspend fun run(c: Context, manual: Boolean = false): String = withContext(Dispatchers.IO) {
        if (!Capability.FILES.granted(c)) return@withContext "NO ACCESS: All files permission is off (Systems → Permissions & startup → Phone Access)."
        if (!manual && !enabled(c)) return@withContext "Smart clean is switched off."
        if (!lock.tryLock()) return@withContext "Smart clean is already running."
        try {
            _status.value = _status.value.copy(running = true, step = "Starting")
            val now = System.currentTimeMillis()
            val prot = protectedFolders(c)
            val kept = kept(c)
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(now))
            val log = StringBuilder()

            step("Emptying old bin items")
            emptyBin(c, KEEP_DAYS)

            // 1. certain junk → deleted for good
            step("Looking for junk")
            val junk = junk(c, now, prot)
            val junkCounts = LinkedHashMap<String, Int>()
            var deleted = 0
            var freed = 0L
            val gonePaths = mutableListOf<String>()
            for ((f, what) in junk) {
                ensureActive()
                val len = if (f.isFile) f.length() else 0L
                if (f.delete()) {
                    deleted++; freed += len; gonePaths += f.path
                    junkCounts[what] = (junkCounts[what] ?: 0) + 1
                    log.append("$stamp  deleted ${Cards.show(f)}  ($what)\n")
                }
            }
            if (gonePaths.isNotEmpty()) MediaScannerConnection.scanFile(c, gonePaths.toTypedArray(), null, null)

            // 2. probably useless → Spartan Bin
            val binned = mutableListOf<BinItem>()
            var note = ""
            if (manual || batteryOk(c)) {
                val picks = candidates(c, now, prot, kept)
                step("Moving ${picks.size} file(s) to the Spartan Bin")
                for ((f, kind, why) in picks) {
                    ensureActive()
                    moveToBin(f, kind, why)?.let { binned += it; log.append("$stamp  to bin ${Cards.show(f)}  ($why)\n") }
                }
                if (binned.isNotEmpty()) {
                    synchronized(binLock) { writeBin(c, readBin(c) + binned) }
                    MediaScannerConnection.scanFile(c, binned.map { it.original }.toTypedArray(), null, null)
                }
                note = lastNote
            } else note = "The photo check waits until the phone is charging or above 30% battery."

            if (log.isNotEmpty()) runCatching { logFile(c).appendText(log.toString()) }
            val binBytes = binned.sumOf { it.size }
            val summary = buildString {
                if (deleted == 0 && binned.isEmpty()) append("Nothing useless found — the phone is tidy.")
                if (deleted > 0) append("Deleted $deleted junk file(s) for good (${PhoneData.size(freed)}): " +
                    junkCounts.entries.joinToString(", ") { "${it.value} ${it.key}" } + ". ")
                if (binned.isNotEmpty()) {
                    val byKind = binned.groupingBy { it.kind }.eachCount()
                    append("Moved ${binned.size} file(s) (${PhoneData.size(binBytes)}) to the Spartan Bin: " +
                        byKind.entries.joinToString(", ") { (k, n) -> "$n × " + (runCatching { Kind.valueOf(k).label.substringBefore(" (") }.getOrDefault(k)).lowercase() } +
                        ". They stay $KEEP_DAYS days — restore any in Systems → Automations → Smart Clean.")
                }
                if (note.isNotBlank()) append(" ").append(note)
            }.trim()
            val pr = p(c)
            pr.edit().putLong("last", now).putString("lastSummary", summary)
                .putInt("totalDeleted", pr.getInt("totalDeleted", 0) + deleted + binned.size)
                .putLong("totalFreed", pr.getLong("totalFreed", 0) + freed + binBytes).apply()
            if (freed + binBytes > 0) runCatching { com.masterchief.v2.extras.Medals.add(c, "clean_sweep", ((freed + binBytes) / 1_048_576L).toInt().coerceAtLeast(1)) }
            if (!manual && (deleted > 0 || binned.isNotEmpty())) notify(c, deleted, freed, binned.size, binBytes)
            summary
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            "Smart clean stopped: ${e.message}"
        } finally {
            _status.value = _status.value.copy(running = false, step = "")
            lock.unlock()
            refresh(c)
        }
    }

    fun logFile(c: Context) = File(c.filesDir, "smart-clean.log")

    // ---------------------------------------------------------------- tier 1: certain junk

    private val PARTIAL = setOf("crdownload", "part", "partial", "download", "tmp", "temp", "opdownload")
    private val KEEP_EMPTY = Regex("(?i)^(sent|private|whatsapp.*|telegram.*|dcim|camera|pictures|download|documents|music|movies)$")

    private fun junk(c: Context, now: Long, prot: List<String>): List<Pair<File, String>> {
        val out = mutableListOf<Pair<File, String>>()
        val dirs = mutableListOf<File>()
        val pm = c.packageManager
        for (root in Cards.roots()) root.walkTopDown()
            .onEnter { d ->
                if (d == root) return@onEnter true
                val r = rel(d).lowercase()
                val ok = !r.startsWith("android/data") && !r.startsWith("android/obb") && !r.startsWith(".spartanbin") &&
                    (!d.name.startsWith(".") || d.name.lowercase() in setOf(".thumbnails", ".statuses")) && !isProtected(c, d, prot)
                if (ok && dirs.size < 20_000) dirs += d
                ok
            }
            .filter { it.isFile }
            .forEach { f ->
                val r = "/" + rel(f).lowercase()
                val age = now - f.lastModified()
                val ext = f.extension.lowercase()
                when {
                    "/.thumbnails/" in r && age > DAY -> out += f to "gallery thumbnails"
                    "/.statuses/" in r && age > 2 * DAY -> out += f to "viewed WhatsApp statuses"
                    ext == "apk" && age > DAY && !r.startsWith("/android/") && installed(pm, f) -> out += f to "installers for apps you already have"
                    ext in PARTIAL && r.startsWith("/download/") && age > 2 * DAY -> out += f to "unfinished downloads"
                }
            }
        dirs.filter { d ->
            val r = rel(d)
            r.count { it == '/' } >= 1 && !r.lowercase().startsWith("android") && !KEEP_EMPTY.matches(d.name) &&
                now - d.lastModified() > 7 * DAY && d.listFiles()?.isEmpty() == true
        }.forEach { out += it to "empty folders" }
        return out
    }

    /** True when this .apk is for an app that's installed at the same or a newer version. */
    @Suppress("DEPRECATION")
    private fun installed(pm: PackageManager, f: File): Boolean = runCatching {
        val a = pm.getPackageArchiveInfo(f.path, 0) ?: return@runCatching false
        val i = pm.getPackageInfo(a.packageName, 0)
        i.longVersionCode >= a.longVersionCode
    }.getOrDefault(false)

    // ---------------------------------------------------------------- tier 2: probably useless

    private class Pic(val path: String, val taken: Long, val size: Long, val w: Int, val h: Int)
    private class Feat(val hash: Long, val edge: Float, val ratio: Float, val mean: Float, val std: Float)
    private data class Pick(val file: File, val kind: Kind, val why: String)

    @Volatile private var lastNote = ""

    private suspend fun candidates(c: Context, now: Long, prot: List<String>, kept: Set<String>): List<Pick> {
        lastNote = ""
        val picks = mutableListOf<Pick>()
        val pics = mutableListOf<Pic>()
        val roots = Cards.roots()
        val keptRel = kept.mapTo(HashSet()) { rel(File(it)) }     // a restored file stays safe when its folder is moved to the card
        c.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(
                MediaStore.Images.Media.DATA, MediaStore.Images.Media.DATE_TAKEN, MediaStore.Images.Media.DATE_MODIFIED,
                MediaStore.Images.Media.SIZE, MediaStore.Images.Media.WIDTH, MediaStore.Images.Media.HEIGHT, MediaStore.MediaColumns.IS_FAVORITE,
            ),
            null, null, null
        )?.use { cur ->
            while (cur.moveToNext()) {
                val path = cur.getString(0) ?: continue
                if (cur.getInt(6) == 1 || rel(File(path)) in keptRel) continue          // favourites and restored files are never touched
                val modified = cur.getLong(2) * 1000
                val taken = cur.getLong(1).takeIf { it > 0 } ?: modified
                pics += Pic(path, taken, cur.getLong(3), cur.getInt(4), cur.getInt(5))
            }
        }
        val usable = pics.filter { val f = File(it.path); f.isFile && Cards.rootOf(it.path, roots) != null && !isProtected(c, f, prot) }

        val cache = loadCache(c)
        var analysed = 0
        fun feat(p: Pic): Feat? {
            val key = "${p.size}|${File(p.path).lastModified()}"
            cache[p.path]?.let { (k, f) -> if (k == key) return f }
            if (analysed >= ANALYSE_PER_RUN) return null
            analysed++
            val f = features(p.path) ?: return null
            cache[p.path] = key to f
            return f
        }

        // --- camera photos: bursts, black and blurry shots
        val camera = usable.filter {
            val l = it.path.lowercase()
            "/dcim/" in l && "screenshot" !in l && now - it.taken > 2 * DAY
        }.sortedBy { it.taken }
        step("Checking ${camera.size} camera photos")
        val binnedHere = HashSet<String>()
        if (kindOn(c, Kind.BURST)) {
            var group = mutableListOf<Pic>()
            fun flush() {
                if (group.size >= 2) {
                    val withF = group.mapNotNull { p -> feat(p)?.let { p to it } }
                    if (withF.size == group.size) {
                        val ranked = withF.sortedWith(compareByDescending<Pair<Pic, Feat>> { it.second.edge }.thenByDescending { it.first.size })
                        val keepers = mutableListOf<Pair<Pic, Feat>>()
                        for (pf in ranked) {
                            val twin = keepers.firstOrNull { k ->
                                (k.first.w > k.first.h) == (pf.first.w > pf.first.h) &&
                                    java.lang.Long.bitCount(k.second.hash xor pf.second.hash) <= SAME_PICTURE
                            }
                            if (twin == null) keepers += pf
                            else {
                                picks += Pick(File(pf.first.path), Kind.BURST, "near-identical to ${File(twin.first.path).name}, which is sharper — kept that one")
                                binnedHere += pf.first.path
                            }
                        }
                    }
                }
                group = mutableListOf()
            }
            // phone and card apart: the same photo on both is a backup, not a burst
            for (here in camera.groupBy { Cards.rootOf(it.path, roots) }.values) {
                for (p in here) {
                    if (group.isNotEmpty() && p.taken - group.last().taken > BURST_GAP) flush()
                    group += p
                }
                flush()
            }
        }
        val dark = kindOn(c, Kind.DARK)
        val blurry = kindOn(c, Kind.BLURRY)
        if (dark || blurry) {
            val accidental = mutableListOf<Pick>()
            var checked = 0
            for (p in camera) {
                if (p.path in binnedHere) continue
                val f = feat(p) ?: continue
                checked++
                when {
                    dark && f.mean < 14f && f.std < 10f -> accidental += Pick(File(p.path), Kind.DARK, "almost completely black — taken in a pocket or with the lens covered")
                    dark && f.std < 3f -> accidental += Pick(File(p.path), Kind.DARK, "blank — no detail at all")
                    blurry && f.edge < 25f && f.ratio < 0.5f -> accidental += Pick(File(p.path), Kind.BLURRY, "very blurry — nothing in it is in focus")
                }
            }
            // safety: if an unusual share of photos looks "accidental", trust the photos, not the detector
            if (accidental.size > 20 && accidental.size * 10 > checked) {
                lastNote = "Skipped the blurry/dark photo check this time: it flagged ${accidental.size} of $checked photos, which is too many to be sure."
            } else picks += accidental
        }

        // --- screenshots and WhatsApp forwards, by the text in them
        var ocr = 0
        suspend fun text(p: Pic): String? {
            val key = "${p.size}|${File(p.path).lastModified()}"
            cache["ocr:" + p.path]?.let { (k, f) -> if (k == key) return ocrText[p.path] ?: "" }
            PhotoIndex.textOf(c, p.path)?.let { return it }
            if (ocr >= OCR_PER_RUN) return null
            ocr++
            val t = runCatching { PhotoIndex.readText(p.path) }.getOrDefault("")
            ocrText[p.path] = t.take(400)
            cache["ocr:" + p.path] = key to Feat(0, 0f, 0f, 0f, 0f)
            return t
        }
        val shots = usable.filter { "screenshot" in it.path.lowercase() }
        if (shots.isNotEmpty() && (kindOn(c, Kind.OTP) || kindOn(c, Kind.DELIVERY) || kindOn(c, Kind.TICKET) || kindOn(c, Kind.RECEIPT))) {
            step("Reading ${shots.size} screenshots")
            for (p in shots.sortedBy { it.taken }) {
                val age = now - p.taken
                if (age < 3 * DAY) continue
                val t = (text(p) ?: continue).lowercase()
                if (t.isBlank()) continue
                val pick = when {
                    kindOn(c, Kind.OTP) && OTP.containsMatchIn(t) && t.length < 900 -> Pick(File(p.path), Kind.OTP, "one-time code — expired long ago")
                    kindOn(c, Kind.DELIVERY) && age > 30 * DAY && DELIVERY.containsMatchIn(t) -> Pick(File(p.path), Kind.DELIVERY, "old delivery / order tracking")
                    kindOn(c, Kind.TICKET) && age > 60 * DAY && TICKET.containsMatchIn(t) -> Pick(File(p.path), Kind.TICKET, "old ticket / boarding pass")
                    kindOn(c, Kind.RECEIPT) && age > 90 * DAY && RECEIPT.containsMatchIn(t) -> Pick(File(p.path), Kind.RECEIPT, "payment confirmation over 3 months old")
                    else -> null
                }
                if (pick != null) picks += pick
            }
        }
        if (kindOn(c, Kind.GREETING)) {
            val wa = usable.filter { val l = it.path.lowercase(); "/whatsapp images/" in l && "/sent/" !in l && now - it.taken > 14 * DAY }
            if (wa.isNotEmpty()) step("Reading ${wa.size} WhatsApp images")
            for (p in wa.sortedByDescending { it.taken }) {
                val t = (text(p) ?: continue).lowercase()
                if (t.length in 6..300 && GREETING.containsMatchIn(t)) picks += Pick(File(p.path), Kind.GREETING, "forwarded greeting image")
            }
        }
        saveCache(c, cache, usable.mapTo(HashSet()) { it.path })

        // --- old WhatsApp GIFs (stored as small videos)
        if (kindOn(c, Kind.GIF)) {
            for (root in roots) listOf("Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Animated Gifs", "WhatsApp/Media/WhatsApp Animated Gifs").forEach { d ->
                File(root, d).listFiles()?.forEach { f ->
                    if (f.isFile && !f.name.startsWith(".") && now - f.lastModified() > 30 * DAY && rel(f) !in keptRel && !isProtected(c, f, prot))
                        picks += Pick(f, Kind.GIF, "WhatsApp GIF received over a month ago")
                }
            }
        }
        return picks.distinctBy { it.file.path }
    }

    private val OTP = Regex("\\b(otp|one[- ]time (password|code|pin)|verification code|security code|login code|confirmation code|your code is|do not share (this|your) (code|otp))\\b")
    private val DELIVERY = Regex("out for delivery|has been delivered|was delivered|tracking (number|no|id)|track (your|my) (order|package|parcel)|order (#|no\\.?|number|id)|has (been )?shipped|estimated delivery|dispatched|rider is")
    private val TICKET = Regex("boarding pass|e-?ticket|\\bgate\\b.{0,40}\\bseat\\b|\\bpnr\\b|booking (reference|ref|code)|admit one|ticket (no|number|id)")
    private val RECEIPT = Regex("transaction (successful|completed|receipt|details)|transfer (successful|completed)|payment (successful|received|completed|receipt)|debit alert|credit alert|session id|amount (paid|sent)")
    private val GREETING = Regex("good ?(morning|night|afternoon|evening)|happy (new month|new week|sunday|monday|tuesday|wednesday|thursday|friday|saturday|weekend)|have a (blessed|nice|great|wonderful|lovely|beautiful) (day|week|weekend|night)|blessed (day|week|morning|sunday)|god bless you|share (this|it) (with|to)|forward (this|it) to|send (this|it) to \\d+")

    private val ocrText = java.util.concurrent.ConcurrentHashMap<String, String>()

    // ---------------------------------------------------------------- picture analysis

    /** Sharpness, contrast and a 64-bit picture fingerprint, from a 512 px copy. */
    private fun features(path: String): Feat? {
        val b = PhotoIndex.load(path, 512) ?: return null
        try {
            val w = b.width
            val h = b.height
            if (w < 16 || h < 16) return null
            val px = IntArray(w * h)
            b.getPixels(px, 0, w, 0, 0, w, h)
            val g = IntArray(w * h) { i ->
                val v = px[i]
                (((v shr 16) and 255) * 299 + ((v shr 8) and 255) * 587 + (v and 255) * 114) / 1000
            }
            var sum = 0.0
            var sq = 0.0
            for (v in g) { sum += v; sq += v.toDouble() * v }
            val n = g.size
            val mean = sum / n
            val std = sqrt(max(0.0, sq / n - mean * mean))

            // strongest edges (99.5th percentile of the local gradient): low = nothing is in focus
            val hist = LongArray(256)
            var count = 0L
            for (y in 0 until h) for (x in 1 until w - 1) { hist[abs(g[y * w + x + 1] - g[y * w + x - 1])]++; count++ }
            for (y in 1 until h - 1) for (x in 0 until w) { hist[abs(g[(y + 1) * w + x] - g[(y - 1) * w + x])]++; count++ }
            val need = max(1L, (count * 0.005).toLong())
            var acc = 0L
            var edge = 255
            while (edge > 0) { acc += hist[edge]; if (acc >= need) break; edge-- }

            // difference hash on a 9×8 grid of area averages
            val cells = DoubleArray(72)
            val counts = IntArray(72)
            for (y in 0 until h) {
                val cy = y * 8 / h
                for (x in 0 until w) { val i = cy * 9 + x * 9 / w; cells[i] += g[y * w + x].toDouble(); counts[i]++ }
            }
            var hash = 0L
            var bit = 0
            for (r in 0 until 8) for (col in 0 until 8) {
                val a = cells[r * 9 + col] / max(1, counts[r * 9 + col])
                val bb = cells[r * 9 + col + 1] / max(1, counts[r * 9 + col + 1])
                if (bb > a) hash = hash or (1L shl bit)
                bit++
            }
            return Feat(hash, edge.toFloat(), (edge / max(std, 1.0)).toFloat(), mean.toFloat(), std.toFloat())
        } finally {
            b.recycle()
        }
    }

    private fun cacheFile(c: Context) = File(c.filesDir, "smartclean-cache.tsv")

    private fun loadCache(c: Context): HashMap<String, Pair<String, Feat>> {
        val m = HashMap<String, Pair<String, Feat>>()
        runCatching {
            cacheFile(c).forEachLine { line ->
                runCatching {
                    val x = line.split('\t')
                    if (x.size >= 7) m[x[0]] = x[1] to Feat(java.lang.Long.parseUnsignedLong(x[2], 16), x[3].toFloat(), x[4].toFloat(), x[5].toFloat(), x[6].toFloat())
                    if (x.size >= 8 && x[0].startsWith("ocr:")) ocrText[x[0].removePrefix("ocr:")] = x[7]
                }
            }
        }
        return m
    }

    private fun saveCache(c: Context, m: Map<String, Pair<String, Feat>>, present: Set<String>) = runCatching {
        val sb = StringBuilder()
        for ((path, v) in m) {
            val real = path.removePrefix("ocr:")
            if (real !in present) continue
            val f = v.second
            sb.append(path).append('\t').append(v.first).append('\t').append(java.lang.Long.toHexString(f.hash)).append('\t')
                .append(f.edge).append('\t').append(f.ratio).append('\t').append(f.mean).append('\t').append(f.std)
            if (path.startsWith("ocr:")) sb.append('\t').append(ocrText[real].orEmpty().replace(Regex("[\\t\\n\\r]+"), " "))
            sb.append('\n')
        }
        val tmp = File(c.filesDir, "smartclean-cache.tmp")
        tmp.writeText(sb.toString())
        if (!tmp.renameTo(cacheFile(c))) { cacheFile(c).writeText(sb.toString()); tmp.delete() }
    }

    // ---------------------------------------------------------------- telling the user

    private fun notify(c: Context, deleted: Int, freed: Long, binned: Int, binBytes: Long) {
        if (ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = c.getSystemService(NotificationManager::class.java)
        val ch = com.masterchief.v2.sound.Tones.channel(c, "spartan_cleanup", "Spartan OS updates", NotificationManager.IMPORTANCE_DEFAULT, com.masterchief.v2.sound.Sfx.CLEAN)
        val open = PendingIntent.getActivity(
            c, 7902, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val text = listOfNotNull(
            if (deleted > 0) "$deleted junk files deleted (${PhoneData.size(freed)})" else null,
            if (binned > 0) "$binned useless files moved to the Spartan Bin (${PhoneData.size(binBytes)}) — kept $KEEP_DAYS days in case you want any back" else null,
        ).joinToString(". ")
        nm.notify(
            7902,
            NotificationCompat.Builder(c, ch)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle("Smart clean")
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text + "\nSystems → Automations → Smart Clean to review or restore."))
                .setContentIntent(open).setAutoCancel(true).build()
        )
    }

    /** A short report for Cortana. */
    fun report(c: Context): String {
        refresh(c)
        val s = _status.value
        val items = bin(c)
        val fmt = SimpleDateFormat("d MMM", Locale.getDefault())
        return buildString {
            append("SMART CLEAN: ").append(if (enabled(c)) "ON (runs by itself about twice a day)" else "OFF").append('\n')
            if (s.lastRun > 0) append("Last run ").append(SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(Date(s.lastRun))).append(": ").append(s.lastSummary).append('\n')
            append("All time: ${s.totalDeleted} files cleared, ${PhoneData.size(s.totalFreed)}.\n")
            append("Kinds switched off: ").append(Kind.entries.filter { !kindOn(c, it) }.joinToString { it.label }.ifBlank { "none" }).append('\n')
            append("Protected folders: ").append(protectedFolders(c).joinToString().ifBlank { "none (Documents is always protected)" }).append('\n')
            append("SPARTAN BIN: ${items.size} files, ${PhoneData.size(s.binBytes)}")
            if (items.isNotEmpty()) {
                append(" (id · file · why · binned):\n")
                items.take(40).forEach { append("• ${it.id} · ${File(it.original).name} · ${it.reason} · ${fmt.format(Date(it.time))}\n") }
            }
        }
    }

    /** Restores bin items whose name, folder or reason matches [query]. */
    fun restoreMatching(c: Context, query: String): String {
        val q = query.lowercase().trim()
        val ids = bin(c).filter { it.id == q || it.original.lowercase().contains(q) || it.reason.lowercase().contains(q) || it.kind.lowercase() == q }.map { it.id }
        return if (ids.isEmpty()) "Nothing in the Spartan Bin matches “$query”." else restore(c, ids)
    }
}
