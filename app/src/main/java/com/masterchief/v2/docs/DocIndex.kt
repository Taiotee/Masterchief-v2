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

    data class Hit(val path: String, val name: String, val modified: Long, val size: Long, val snippet: String, val score: Double)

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

    private fun walk(dir: File, out: MutableList<File>, ocr: Boolean) {
        val items = dir.listFiles() ?: return
        for (f in items) {
            val n = f.name
            if (n.startsWith(".")) continue
            if (f.isDirectory) {
                if (f.path == File(root, "Android").path) continue
                walk(f, out, ocr)
            } else {
                val e = DocText.ext(f)
                if ((e in DocText.DOCUMENTS && f.length() in 1..MAX_FILE) || (ocr && e in DocText.IMAGES && imageWorthReading(f))) out += f
            }
        }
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
            val ocr = ocrEnabled(context)
            _status.value = Status(running = true, lastRun = lastRun(context))
            val files = mutableListOf<File>().also { walk(root, it, ocr) }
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
            todo.forEachIndexed { i, f ->
                ensureActive()
                _status.value = _status.value.copy(scanned = i, total = todo.size, current = f.name)
                val isImage = DocText.ext(f) in DocText.IMAGES
                if (isImage && ocrUsed >= OCR_PER_RUN) return@forEachIndexed
                if (isImage) ocrUsed++
                val text = runCatching { DocText.extract(context, f, MAX_TEXT, ocr) }.getOrDefault("")
                known[f.path]?.first?.let { delete(d, it) }
                val id = d.insert("meta", null, ContentValues().apply {
                    put("path", f.path); put("modified", f.lastModified()); put("size", f.length()); put("chars", text.length)
                })
                if (id > 0) d.insert("doc", null, ContentValues().apply {
                    put("docid", id)
                    put("name", f.nameWithoutExtension.replace(Regex("[_\\-.]+"), " "))
                    put("folder", f.parentFile?.path?.removePrefix(root.path)?.replace('/', ' ') ?: "")
                    put("body", text)
                })
            }
            val now = System.currentTimeMillis()
            context.getSharedPreferences(PREFS, 0).edit().putLong("last", now).apply()
            _status.value = Status(indexed = count(context), lastRun = now)
        } catch (e: Exception) {
            _status.value = Status(indexed = count(context), lastRun = lastRun(context), error = e.message)
        } finally {
            lock.unlock()
        }
    }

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

    /** Re-reads one file now (e.g. one the user just opened or shared). */
    suspend fun indexOne(context: Context, f: File) = withContext(Dispatchers.IO) {
        val text = DocText.extract(context, f, MAX_TEXT, true)
        val d = db(context).writableDatabase
        d.rawQuery("SELECT id FROM meta WHERE path = ?", arrayOf(f.path)).use { if (it.moveToFirst()) delete(d, it.getLong(0)) }
        val id = d.insert("meta", null, ContentValues().apply {
            put("path", f.path); put("modified", f.lastModified()); put("size", f.length()); put("chars", text.length)
        })
        if (id > 0) d.insert("doc", null, ContentValues().apply {
            put("docid", id); put("name", f.nameWithoutExtension.replace(Regex("[_\\-.]+"), " ")); put("folder", ""); put("body", text)
        })
    }

    // ---------------- searching ----------------

    private fun terms(q: String) = q.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 2 }.distinct().take(12)

    /** Finds documents whose name, folder or text match [query]. Best matches first. */
    fun search(context: Context, query: String, limit: Int): List<Hit> {
        val t = terms(query)
        if (t.isEmpty()) return emptyList()
        val d = db(context).readableDatabase
        fun run(expr: String): List<Hit> = runCatching {
            d.rawQuery(
                "SELECT m.path, m.modified, m.size, snippet(doc, '«', '»', '…', -1, 14) FROM doc JOIN meta m ON m.id = doc.docid WHERE doc MATCH ? LIMIT 200",
                arrayOf(expr)
            ).use { c ->
                val out = mutableListOf<Hit>()
                while (c.moveToNext()) {
                    val path = c.getString(0)
                    val name = File(path).name
                    val lname = path.lowercase()
                    val snip = c.getString(3).orEmpty()
                    val inName = t.count { it in File(path).name.lowercase() }
                    val inPath = t.count { it in lname }
                    val inText = snip.count { it == '«' }
                    val ageDays = (System.currentTimeMillis() - c.getLong(1)) / 86_400_000.0
                    val score = inName * 6.0 + inPath * 2.0 + inText + 2.0 / (1 + ageDays / 30)
                    out += Hit(path, name, c.getLong(1), c.getLong(2), snip.replace('\n', ' '), score)
                }
                out
            }
        }.getOrDefault(emptyList())
        val all = run(t.joinToString(" ") { "$it*" })                           // every word
        val some = if (all.size < limit) run(t.joinToString(" OR ") { "$it*" }) else emptyList() // any word
        return (all + some).distinctBy { it.path }.sortedByDescending { it.score }.take(limit)
    }

    private val day = SimpleDateFormat("d MMM yyyy", Locale.getDefault())

    fun describe(h: Hit): String {
        val rel = h.path.removePrefix(root.path + "/")
        val sz = com.masterchief.v2.phone.PhoneData.size(h.size)
        return "$rel ($sz, ${day.format(Date(h.modified))})" + if (h.snippet.isNotBlank()) "\n   “${h.snippet.take(220)}”" else ""
    }
}
