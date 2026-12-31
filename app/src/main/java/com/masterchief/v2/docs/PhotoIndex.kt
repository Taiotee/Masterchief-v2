package com.masterchief.v2.docs

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.location.Geocoder
import android.media.ExifInterface
import android.os.Environment
import android.provider.MediaStore
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.masterchief.v2.phone.Capability
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Makes photos searchable by what's in them: on-phone image labels (car, beach, food, document…),
 * any text in the picture, where and when it was taken. Kept privately on the phone.
 */
object PhotoIndex {

    data class Status(val running: Boolean = false, val done: Int = 0, val total: Int = 0, val indexed: Int = 0, val error: String? = null)

    data class Hit(val path: String, val taken: Long, val place: String, val labels: String, val text: String, val score: Double)

    private const val PER_RUN = 900

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()
    private val lock = Mutex()

    private class Db(context: Context) : SQLiteOpenHelper(context, "photoindex.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE meta(id INTEGER PRIMARY KEY, path TEXT, taken INTEGER, modified INTEGER, place TEXT, labels TEXT, txt TEXT)")
            db.execSQL("CREATE INDEX meta_taken ON meta(taken)")
            db.execSQL("CREATE VIRTUAL TABLE photo USING fts4(labels, txt, place, whenw, folder, tokenize=porter)")
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}
    }

    @Volatile private var db: Db? = null
    private fun db(context: Context) = db ?: synchronized(this) { db ?: Db(context.applicationContext).also { db = it } }

    fun count(context: Context): Int = runCatching {
        db(context).readableDatabase.rawQuery("SELECT COUNT(*) FROM meta", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }
    }.getOrDefault(0)

    fun refresh(context: Context) {
        if (!_status.value.running) _status.value = _status.value.copy(indexed = count(context))
    }

    private val labeler by lazy { ImageLabeling.getClient(ImageLabelerOptions.Builder().setConfidenceThreshold(0.55f).build()) }
    private val reader by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    // ---------------- indexing ----------------

    private data class Item(val id: Long, val path: String, val taken: Long, val modified: Long, val bucket: String)

    suspend fun update(context: Context) = withContext(Dispatchers.IO) {
        if (!Capability.FILES.granted(context)) return@withContext
        if (!lock.tryLock()) return@withContext
        try {
            val items = mutableListOf<Item>()
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                arrayOf(
                    MediaStore.Images.Media._ID, MediaStore.Images.Media.DATA, MediaStore.Images.Media.DATE_TAKEN,
                    MediaStore.Images.Media.DATE_MODIFIED, MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
                    MediaStore.Images.Media.WIDTH, MediaStore.Images.Media.HEIGHT, MediaStore.Images.Media.SIZE,
                ),
                null, null, "${MediaStore.Images.Media.DATE_TAKEN} DESC"
            )?.use { c ->
                while (c.moveToNext()) {
                    val w = c.getInt(5); val h = c.getInt(6); val size = c.getLong(7)
                    if (size < 15_000 || (w in 1..299) || (h in 1..299)) continue // stickers, icons
                    val modified = c.getLong(3) * 1000
                    val taken = c.getLong(2).takeIf { it > 0 } ?: modified
                    val path = c.getString(1)
                    if (path != null) items += Item(c.getLong(0), path, taken, modified, c.getString(4).orEmpty())
                }
            }
            val d = db(context).writableDatabase
            val known = HashMap<Long, Long>()
            d.rawQuery("SELECT id, modified FROM meta", null).use { c -> while (c.moveToNext()) known[c.getLong(0)] = c.getLong(1) }
            val present = items.mapTo(HashSet()) { it.id }
            known.keys.filter { it !in present }.forEach { delete(d, it) }

            val todo = items.filter { known[it.id] != it.modified }.take(PER_RUN)
            _status.value = Status(running = true, total = todo.size, indexed = count(context))
            val places = HashMap<String, String>()
            todo.forEachIndexed { i, item ->
                ensureActive()
                _status.value = _status.value.copy(done = i)
                val (labels, text) = analyse(item.path)
                val place = place(context, item.path, places)
                if (known.containsKey(item.id)) delete(d, item.id)
                d.insert("meta", null, ContentValues().apply {
                    put("id", item.id); put("path", item.path); put("taken", item.taken); put("modified", item.modified)
                    put("place", place); put("labels", labels); put("txt", text)
                })
                d.insert("photo", null, ContentValues().apply {
                    put("docid", item.id); put("labels", labels); put("txt", text); put("place", place)
                    put("whenw", whenWords(item.taken)); put("folder", item.bucket)
                })
            }
            _status.value = Status(indexed = count(context))
        } catch (e: Exception) {
            _status.value = Status(indexed = count(context), error = e.message)
        } finally {
            lock.unlock()
        }
    }

    private fun delete(d: SQLiteDatabase, id: Long) {
        d.delete("photo", "docid = ?", arrayOf(id.toString()))
        d.delete("meta", "id = ?", arrayOf(id.toString()))
    }

    fun clear(context: Context) {
        val d = db(context).writableDatabase
        d.execSQL("DELETE FROM photo"); d.execSQL("DELETE FROM meta")
        _status.value = Status()
    }

    /** Downscaled, upright bitmap of a photo (max [max] px). */
    fun load(path: String, max: Int): Bitmap? = runCatching {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, o)
        var s = 1
        while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= max) s *= 2
        val b = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = s }) ?: return@runCatching null
        val rot = when (ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        if (rot == 0f) b else Bitmap.createBitmap(b, 0, 0, b.width, b.height, android.graphics.Matrix().apply { postRotate(rot) }, true).also { if (it != b) b.recycle() }
    }.getOrNull()

    fun jpeg(path: String, max: Int = 1024): ByteArray? = load(path, max)?.let { b ->
        ByteArrayOutputStream().use { out -> b.compress(Bitmap.CompressFormat.JPEG, 82, out); b.recycle(); out.toByteArray() }
    }

    /** Everything known about the photos: path, when taken, place, labels, text. */
    fun each(context: Context, row: (String, Long, String, String, String) -> Unit) = runCatching {
        db(context).readableDatabase.rawQuery("SELECT path, taken, place, labels, txt FROM meta", null).use { c ->
            while (c.moveToNext()) row(c.getString(0) ?: continue, c.getLong(1), c.getString(2).orEmpty(), c.getString(3).orEmpty(), c.getString(4).orEmpty())
        }
    }

    /** Text already read from this picture by the photo index, if it has been indexed. */
    fun textOf(context: Context, path: String): String? = runCatching {
        db(context).readableDatabase.rawQuery("SELECT txt FROM meta WHERE path = ? LIMIT 1", arrayOf(path)).use { if (it.moveToFirst()) it.getString(0).orEmpty() else null }
    }.getOrNull()

    /** Reads the text in a picture, on the phone. */
    suspend fun readText(path: String): String {
        val b = load(path, 1024) ?: return ""
        return try {
            runCatching { reader.process(InputImage.fromBitmap(b, 0)).await().text }.getOrDefault("").replace(Regex("\\s+"), " ").take(1500)
        } finally {
            b.recycle()
        }
    }

    private suspend fun analyse(path: String): Pair<String, String> {
        val b = load(path, 1024) ?: return "" to ""
        return try {
            val img = InputImage.fromBitmap(b, 0)
            val labels = runCatching { labeler.process(img).await().sortedByDescending { it.confidence }.joinToString(" ") { it.text.lowercase() } }.getOrDefault("")
            val text = runCatching { reader.process(img).await().text }.getOrDefault("").replace(Regex("\\s+"), " ").take(1500)
            labels to text
        } finally {
            b.recycle()
        }
    }

    @Suppress("DEPRECATION")
    private fun place(context: Context, path: String, cache: HashMap<String, String>): String = runCatching {
        if (!Capability.PHOTO_PLACES.granted(context)) return@runCatching ""
        val ll = FloatArray(2)
        if (!ExifInterface(path).getLatLong(ll)) return@runCatching ""
        val key = "%.2f,%.2f".format(ll[0], ll[1])
        cache.getOrPut(key) {
            if (!Geocoder.isPresent()) return@getOrPut ""
            Geocoder(context, Locale.getDefault()).getFromLocation(ll[0].toDouble(), ll[1].toDouble(), 1)?.firstOrNull()?.let { a ->
                listOfNotNull(a.featureName?.takeIf { it.any(Char::isLetter) }, a.subLocality, a.locality, a.subAdminArea, a.adminArea, a.countryName)
                    .distinct().joinToString(", ")
            } ?: ""
        }
    }.getOrDefault("")

    private fun whenWords(ms: Long): String {
        val c = Calendar.getInstance().apply { timeInMillis = ms }
        val hour = c.get(Calendar.HOUR_OF_DAY)
        val part = when (hour) { in 5..11 -> "morning"; in 12..16 -> "afternoon"; in 17..20 -> "evening"; else -> "night" }
        val extra = when {
            c.get(Calendar.MONTH) == Calendar.DECEMBER && c.get(Calendar.DAY_OF_MONTH) in 24..26 -> " christmas"
            c.get(Calendar.MONTH) == Calendar.DECEMBER && c.get(Calendar.DAY_OF_MONTH) == 31 || c.get(Calendar.MONTH) == Calendar.JANUARY && c.get(Calendar.DAY_OF_MONTH) == 1 -> " newyear"
            else -> ""
        }
        val dow = c.get(Calendar.DAY_OF_WEEK)
        return SimpleDateFormat("yyyy MMMM MMM EEEE", Locale.ENGLISH).format(Date(ms)).lowercase() + " $part" +
            (if (dow == Calendar.SATURDAY || dow == Calendar.SUNDAY) " weekend" else "") + extra
    }

    // ---------------- searching ----------------

    private val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
    fun parseDay(s: String?, endOfDay: Boolean): Long? = s?.takeIf { it.isNotBlank() }?.let {
        runCatching { dayFmt.parse(it.trim().take(10))!!.time + if (endOfDay) 86_399_999L else 0L }.getOrNull()
    }

    /** Photos matching [query] (things, text, place) taken between [from] and [to]. */
    fun search(context: Context, query: String?, from: Long?, to: Long?, limit: Int): List<Hit> {
        val d = db(context).readableDatabase
        val t = query.orEmpty().lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 2 && it !in STOP }.distinct().take(10)
        val range = buildString {
            if (from != null) append(" AND m.taken >= $from")
            if (to != null) append(" AND m.taken <= $to")
        }
        fun rows(sql: String, args: Array<String>): List<Hit> = runCatching {
            d.rawQuery(sql, args).use { c ->
                val out = mutableListOf<Hit>()
                while (c.moveToNext()) {
                    val labels = c.getString(3).orEmpty(); val text = c.getString(4).orEmpty(); val place = c.getString(2).orEmpty()
                    val hay = "$labels $text $place".lowercase()
                    val score = t.count { it in labels.lowercase() } * 3.0 + t.count { it in hay } + 1.0 / (1 + (System.currentTimeMillis() - c.getLong(1)) / 8.64e7 / 60)
                    out += Hit(c.getString(0), c.getLong(1), place, labels, text, score)
                }
                out
            }
        }.getOrDefault(emptyList())
        val base = "SELECT m.path, m.taken, m.place, m.labels, m.txt FROM meta m"
        if (t.isEmpty()) return rows("$base WHERE 1=1$range ORDER BY m.taken DESC LIMIT $limit", emptyArray())
        val match = "$base JOIN photo ON photo.docid = m.id WHERE photo MATCH ?$range LIMIT 400"
        val all = rows(match, arrayOf(t.joinToString(" ") { "$it*" }))
        val some = if (all.size < limit) rows(match, arrayOf(t.joinToString(" OR ") { "$it*" })) else emptyList()
        return (all + some).distinctBy { it.path }.sortedByDescending { it.score }.take(limit)
    }

    private val STOP = setOf("photo", "photos", "picture", "pictures", "pic", "pics", "image", "images", "of", "my", "the", "me", "show", "find", "and", "with", "from", "in", "at", "on", "a")

    private val nice = SimpleDateFormat("d MMM yyyy HH:mm", Locale.getDefault())

    fun describe(h: Hit): String {
        val rel = h.path.removePrefix(Environment.getExternalStorageDirectory().path + "/")
        return "$rel · ${nice.format(Date(h.taken))}" +
            (if (h.place.isNotBlank()) " · ${h.place}" else "") +
            (if (h.labels.isNotBlank()) " · shows: ${h.labels.split(' ').take(6).joinToString(", ")}" else "") +
            (if (h.text.isNotBlank()) " · text: “${h.text.take(80)}”" else "")
    }

    fun exists(path: String) = File(path).isFile
}
