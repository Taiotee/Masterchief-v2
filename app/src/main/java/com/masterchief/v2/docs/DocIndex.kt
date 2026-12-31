package com.masterchief.v2.docs

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Environment
import com.masterchief.v2.phone.Capability
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A private full-text index of what's written inside the user's documents (and, optionally,
 * screenshots and photos of documents), so files can be found by content, not just name.
 * Kept in the app's own storage; never leaves the phone.
 */
object DocIndex {

    data class Status(
        val running: Boolean = false,
        val scanned: Int = 0,
        val indexed: Int = 0,
        val total: Int = 0,
        val current: String = "",
        val lastRun: Long = 0,
        val error: String? = null,
    )

    data class Hit(val path: String, val name: String, val modified: Long, val size: Long, val snippet: String, val score: Double, val about: String = "")

    private const val MAX_FILE = 40L * 1024 * 1024
    private const val MAX_TEXT = 200_000
    private const val OCR_PER_RUN = 250
    private const val PREFS = "doc_index"

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()
    private val lock = Mutex()

    private class Db(context: Context) : SQLiteOpenHelper(context, "docindex.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE meta(id INTEGER PRIMARY KEY AUTOINCREMENT, path TEXT UNIQUE, modified INTEGER, size INTEGER, chars INTEGER)")
            db.execSQL("CREATE VIRTUAL TABLE doc USING fts4(name, folder, body, tokenize=porter)")
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}
    }

    @Volatile private var db: Db? = null
    private fun db(context: Context) = db ?: synchronized(this) { db ?: Db(context.applicationContext).also { db = it } }

    fun ocrEnabled(context: Context) = context.getSharedPreferences(PREFS, 0).getBoolean("ocr", true)
    fun setOcr(context: Context, on: Boolean) = context.getSharedPreferences(PREFS, 0).edit().putBoolean("ocr", on).apply()
    fun lastRun(context: Context) = context.getSharedPreferences(PREFS, 0).getLong("last", 0)

    fun count(context: Context): Int = runCatching {
        db(context).readableDatabase.rawQuery("SELECT COUNT(*) FROM meta WHERE chars > 0", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }
    }.getOrDefault(0)

    fun refreshStatus(context: Context) {
        if (!_status.value.running) _status.value = _status.value.copy(indexed = count(context), lastRun = lastRun(context))
    }

    // ---------------- what gets indexed ----------------

    private val root get() = Environment.getExternalStorageDirectory()

    /** Folders whose pictures are worth reading (screenshots, downloads, scans, shared documents). */
    private fun imageWorthReading(f: File): Boolean {
        val p = f.path.lowercase()
        return listOf("/screenshots", "/download", "/documents", "/scan", "whatsapp documents", "/receipts", "/bank", "/statements").any { it in p } &&
            f.length() in 20_000..15_000_000
    }

    /** The phone's own storage and, if there is one, the memory card. */
    private fun roots(context: Context): List<File> = (listOf(root) + runCatching {
        context.getExternalFilesDirs(null).filterNotNull().map { File(it.path.substringBefore("/Android/")) }
    }.getOrDefault(emptyList())).distinctBy { it.path }.filter { it.isDirectory }

    /** WhatsApp and other chat apps keep what was sent to the user in here. */
    private fun chatFolder(f: File) = "/Android/media/" in f.path

    private fun walk(dir: File, out: MutableList<File>, ocr: Boolean) {
        val items = dir.listFiles() ?: return
        for (f in items) {
            val n = f.name
            if (n.startsWith(".") || n == com.masterchief.v2.storage.CardRules.BACKUP) continue
            if (f.isDirectory) {
                // app storage is closed to other apps; Android/media is where chat apps keep received files
                if (dir.name == "Android" && n != "media") continue
                walk(f, out, ocr)
            } else {
                val e = DocText.ext(f)
                if ((DocText.readable(f) && e !in DocText.IMAGES && (!chatFolder(f) || e !in APP_FILES) && f.length() in 1..MAX_FILE) || (ocr && e in DocText.IMAGES && imageWorthReading(f))) out += f
            }
        }
    }

    /** Settings and logs that apps leave in their folders: not the user's documents. */
    private val APP_FILES = setOf("json", "xml", "log", "ini", "yaml", "yml", "html", "htm", "srt", "md")

    @Volatile private var lastFresh = 0L

    /**
     * Reads what arrived since the last run, so that a file downloaded a minute ago is found too. Takes up to about ten
     * seconds; returns how many documents are still unread (the background run is started for those).
     */
    suspend fun freshen(context: Context): Int = withContext(Dispatchers.IO) {
        if (!Capability.FILES.granted(context) || System.currentTimeMillis() - lastFresh < 60_000L || !lock.tryLock()) return@withContext 0
        val left = try {
            skipStopped(context)
            val t0 = System.currentTimeMillis()
            val files = mutableListOf<File>().also { l -> roots(context).forEach { walk(it, l, ocrEnabled(context)) } }
            val known = HashMap<String, Long>()
            db(context).readableDatabase.rawQuery("SELECT path, modified FROM meta", null).use { c -> while (c.moveToNext()) known[c.getString(0)] = c.getLong(1) }
            val todo = files.filter { known[it.path] != it.lastModified() }.sortedByDescending { it.lastModified() }
            var done = 0; var pictures = 0
            for (f in todo) {
                ensureActive()
                if (System.currentTimeMillis() - t0 > 9_000L) break
                if (DocText.ext(f) in DocText.IMAGES && ++pictures > 6) continue
                if (!roomy()) break
                runCatching { indexOne(context, f) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                done++
            }
            lastFresh = System.currentTimeMillis()
            (todo.count { DocText.ext(it) !in DocText.IMAGES } - done).coerceAtLeast(0)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) { 0 } finally { lock.unlock() }
        if (left > 0) IndexWorker.kick(context, 0)   // only now: it needs the same lock
        left
    }

    // ---------------- never bringing the app down ----------------

    /** Notes which file is being read, so that if the app stops in the middle of it that file isn't tried again. */
    private inline fun <T> noted(context: Context, f: File, block: () -> T): T {
        val p = context.getSharedPreferences(PREFS, 0)
        p.edit().putString("reading", "${f.path}|${f.lastModified()}").commit()
        try { return block() } finally { p.edit().remove("reading").commit() }
    }

    /** The app stopped while reading a file: keep its name for the search and leave its text alone until the file changes. */
    private fun skipStopped(context: Context) {
        val p = context.getSharedPreferences(PREFS, 0)
        val note = p.getString("reading", null) ?: return
        p.edit().remove("reading").commit()
        // an update, a restart or a swipe says nothing about the file
        if (!com.masterchief.v2.update.CrashWatch.diedBadly(context)) return
        val f = File(note.substringBeforeLast('|'))
        if (!f.isFile || f.lastModified().toString() != note.substringAfterLast('|')) return
        val d = db(context).writableDatabase
        d.rawQuery("SELECT id FROM meta WHERE path = ?", arrayOf(f.path)).use { if (it.moveToFirst()) delete(d, it.getLong(0)) }
        store(d, f, "")
        com.masterchief.v2.update.CrashWatch.skipped(context, f.name)
    }

    /** Room for another document? Voice, pictures and the screen need theirs first. */
    private suspend fun roomy(): Boolean {
        repeat(4) {
            val r = Runtime.getRuntime()
            if (r.maxMemory() - (r.totalMemory() - r.freeMemory()) > 80L * 1024 * 1024) return true
            r.gc(); kotlinx.coroutines.delay(1_500)
        }
        return false
    }

    private fun store(d: SQLiteDatabase, f: File, text: String) {
        val id = d.insert("meta", null, ContentValues().apply {
            put("path", f.path); put("modified", f.lastModified()); put("size", f.length()); put("chars", text.length)
        })
        if (id > 0) d.insert("doc", null, ContentValues().apply {
            put("docid", id); put("name", f.nameWithoutExtension.replace(Regex("[_\\-.]+"), " ")); put("folder", folder(f)); put("body", text)
        })
    }

    // ---------------- indexing ----------------

    /** Brings the index up to date: new and changed files are read, deleted ones removed. */
    suspend fun update(context: Context) = withContext(Dispatchers.IO) {
        if (!Capability.FILES.granted(context)) {
            _status.value = _status.value.copy(error = "All files access is off (Systems → Permissions & startup → Phone Access)")
            return@withContext
        }
        if (!lock.tryLock()) return@withContext
        try {
            skipStopped(context)
            val ocr = ocrEnabled(context)
            _status.value = Status(running = true, lastRun = lastRun(context))
            val files = mutableListOf<File>().also { l -> roots(context).forEach { walk(it, l, ocr) } }
            val d = db(context).writableDatabase
            val known = HashMap<String, Pair<Long, Long>>() // path -> (id, modified)
            d.rawQuery("SELECT id, path, modified FROM meta", null).use { c ->
                while (c.moveToNext()) known[c.getString(1)] = c.getLong(0) to c.getLong(2)
            }
            // Removed files
            val present = files.mapTo(HashSet()) { it.path }
            known.filterKeys { it !in present }.values.forEach { (id, _) -> delete(d, id) }

            val todo = files.filter { f -> known[f.path]?.second != f.lastModified() }
                .sortedByDescending { it.lastModified() }
            var ocrUsed = 0
            var stopped = false
            for ((i, f) in todo.withIndex()) {
                ensureActive()
                if (!roomy()) { stopped = true; break }          // the rest comes with the next run
                _status.value = _status.value.copy(scanned = i, total = todo.size, current = f.name)
                val isImage = DocText.ext(f) in DocText.IMAGES
                if (isImage && ocrUsed >= OCR_PER_RUN) continue
                if (isImage) ocrUsed++
                val text = noted(context, f) { runCatching { DocText.extract(context, f, MAX_TEXT, ocr) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrDefault("") }
                known[f.path]?.first?.let { delete(d, it) }
                store(d, f, text)
            }
            val now = System.currentTimeMillis()
            context.getSharedPreferences(PREFS, 0).edit().putLong("last", if (stopped) 0L else now).apply()
            _status.value = Status(indexed = count(context), lastRun = now)
        } catch (e: Exception) {
            _status.value = Status(indexed = count(context), lastRun = lastRun(context), error = e.message)
        } finally {
            lock.unlock()
        }
    }

    private fun folder(f: File) = f.parentFile?.path?.removePrefix(root.path)?.replace('/', ' ') ?: ""

    private fun delete(d: SQLiteDatabase, id: Long) {
        d.delete("doc", "docid = ?", arrayOf(id.toString()))
        d.delete("meta", "id = ?", arrayOf(id.toString()))
    }

    fun clear(context: Context) {
        val d = db(context).writableDatabase
        d.execSQL("DELETE FROM doc"); d.execSQL("DELETE FROM meta")
        context.getSharedPreferences(PREFS, 0).edit().remove("last").apply()
        _status.value = Status()
    }

    /** Every document that has been read: path and the beginning of its text. */
    fun each(context: Context, row: (String, String) -> Unit) = runCatching {
        db(context).readableDatabase.rawQuery("SELECT m.path, substr(doc.body, 1, 20000) FROM meta m JOIN doc ON doc.docid = m.id", null).use { c ->
            while (c.moveToNext()) row(c.getString(0) ?: continue, c.getString(1).orEmpty())
        }
    }

    /** Re-reads one file now (e.g. one the user just opened or shared). */
    suspend fun indexOne(context: Context, f: File) = withContext(Dispatchers.IO) {
        val text = noted(context, f) { DocText.extract(context, f, MAX_TEXT, true) }
        val d = db(context).writableDatabase
        d.rawQuery("SELECT id FROM meta WHERE path = ?", arrayOf(f.path)).use { if (it.moveToFirst()) delete(d, it.getLong(0)) }
        store(d, f, text)
    }

    // ---------------- searching ----------------

    /** What to look for besides words. [from] and [to] are when the file was last changed or received. */
    class Only(val type: FindRules.Type? = null, val folder: String = "", val from: Long? = null, val to: Long? = null) {
        val any get() = type != null || folder.isNotBlank() || from != null || to != null
        fun fits(path: String, modified: Long) = (type == null || path.substringAfterLast('.', "").lowercase() in type.ext) &&
            (folder.isBlank() || folder.lowercase().split(Regex("[/ ]+")).all { it in path.substringBeforeLast('/').lowercase() }) &&
            (from == null || modified >= from) && (to == null || modified <= to)
    }

    /** Finds documents whose name, folder or text match [query]. Best matches first; without words, the newest first. */
    fun search(context: Context, query: String, limit: Int, only: Only = Only()): List<Hit> {
        val words = FindRules.terms(query)
        val d = db(context).readableDatabase
        if (query.isBlank() || words.isEmpty()) return if (!only.any && query.isNotBlank()) emptyList() else runCatching {
            d.rawQuery("SELECT m.path, m.modified, m.size, substr(doc.body, 1, 6000) FROM meta m JOIN doc ON doc.docid = m.id ORDER BY m.modified DESC", null).use { c ->
                val out = mutableListOf<Hit>()
                while (c.moveToNext() && out.size < limit) { val p = c.getString(0); if (only.fits(p, c.getLong(1)) && File(p).isFile) out += Hit(p, File(p).name, c.getLong(1), c.getLong(2), "", 0.0, FindRules.about(c.getString(3).orEmpty())) }
                out
            }
        }.getOrDefault(emptyList())
        /** [which]: the word each term of the expression stands for. */
        fun run(expr: String, which: List<Int>): List<Hit> = runCatching {
            d.rawQuery(
                "SELECT m.path, m.modified, m.size, snippet(doc, '«', '»', '…', -1, 14), substr(offsets(doc), 1, 60000), substr(doc.body, 1, 6000) FROM doc CROSS JOIN meta m ON m.id = doc.docid WHERE doc MATCH ? ORDER BY m.modified DESC LIMIT 800",
                arrayOf(expr)
            ).use { c ->
                val out = mutableListOf<Hit>()
                while (c.moveToNext()) {
                    val path = c.getString(0); if (!only.fits(path, c.getLong(1))) continue
                    // offsets: column, term, place, length; column 2 is the text
                    val o = c.getString(4).orEmpty().split(' '); val inText = HashSet<Int>(); var times = 0
                    for (k in 0 until o.size / 4) if (o[k * 4] == "2") { times++; o[k * 4 + 1].toIntOrNull()?.let { t -> which.getOrNull(t)?.let { inText += it } } }
                    val score = FindRules.score(words, File(path).name, path.substringBeforeLast('/').removePrefix(root.path), inText, times, (System.currentTimeMillis() - c.getLong(1)) / 86_400_000.0)
                    out += Hit(path, File(path).name, c.getLong(1), c.getLong(2), c.getString(3).orEmpty().replace('\n', ' '), score, FindRules.about(c.getString(5).orEmpty()))
                }
                out
            }
        }.getOrDefault(emptyList())
        val all = run(words.joinToString(" ") { "${it[0]}*" }, words.indices.toList())     // every word
        val flat = words.flatMapIndexed { i, w -> w.map { it to i } }
        val some = run(flat.joinToString(" OR ") { "${it.first}*" }, flat.map { it.second })  // any word, also written another way
        return (all + some).sortedByDescending { it.score }.distinctBy { it.path }.distinctBy { it.name to it.size }.filter { File(it.path).isFile }.take(limit)
    }

    private val day = SimpleDateFormat("d MMM yyyy", Locale.getDefault())

    fun describe(h: Hit): String {
        val rel = h.path.removePrefix(root.path + "/")
        val sz = com.masterchief.v2.phone.PhoneData.size(h.size)
        return "$rel ($sz, ${day.format(Date(h.modified))})" + (if (h.snippet.isNotBlank()) "\n   “${h.snippet.take(220)}”" else "") + (if (h.about.isNotBlank()) "\n   ${h.about}" else "")
    }
}
