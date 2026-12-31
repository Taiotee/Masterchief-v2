package com.masterchief.v2.storage

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.media.MediaScannerConnection
import android.os.BatteryManager
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.provider.MediaStore
import com.masterchief.v2.auto.SmartClean
import com.masterchief.v2.docs.DocIndex
import com.masterchief.v2.docs.DocText
import com.masterchief.v2.docs.Duplicates
import com.masterchief.v2.docs.PhotoIndex
import com.masterchief.v2.phone.Capability
import com.masterchief.v2.phone.PhoneData.size
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.util.Calendar

/**
 * Looks after the phone's storage by itself, once the user has switched it on: at night on the charger it keeps a second copy of photos,
 * videos and documents on the memory card, finishes the card's full test, and when the phone gets short of room moves over what will be missed
 * least, sorted into folders. It remembers where everything came from, so it can all be put back. Decided on the phone; nothing is uploaded.
 */
internal object Keeper {
    private const val GB = 1L shl 30
    private const val DAY = 86_400_000L
    private const val COPY = "copy"
    private const val MOVED = "moved"

    private fun p(c: Context) = c.getSharedPreferences("keeper", 0)
    private val phone get() = Environment.getExternalStorageDirectory()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun on(c: Context) = p(c).getBoolean("on", false)
    fun setOn(c: Context, v: Boolean) { p(c).edit().putBoolean("on", v).remove("held").remove("last").apply(); if (v) tick(c) }

    // ---------------------------------------------------------------- what is where

    /** [rel]: its place on the phone. [place]: its place on the card. */
    class Row(val rel: String, val place: String, val size: Long, val modified: Long, val cardTime: Long, val sha: ByteArray, val state: String, val batch: Long, val kind: String)

    private class Db(c: Context) : SQLiteOpenHelper(c, "memorycard.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE kept(card TEXT, place TEXT, rel TEXT, size INTEGER, modified INTEGER, cardtime INTEGER, sha BLOB, state TEXT, batch INTEGER, kind TEXT, checked INTEGER, PRIMARY KEY(card, place))")
            db.execSQL("CREATE INDEX kept_rel ON kept(card, rel)")
            db.execSQL("CREATE TABLE stay(rel TEXT PRIMARY KEY, kind TEXT)")
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}
    }
    @Volatile private var db: Db? = null
    private fun db(c: Context): SQLiteDatabase = (db ?: synchronized(this) { db ?: Db(c.applicationContext).also { db = it } }).writableDatabase

    private const val COLS = "rel, place, size, modified, cardtime, sha, state, batch, kind"
    private fun rows(c: Context, where: String, vararg args: String): List<Row> = db(c).rawQuery("SELECT $COLS FROM kept WHERE $where", arrayOf(*args)).use { q ->
        val out = ArrayList<Row>(q.count)
        while (q.moveToNext()) out += Row(q.getString(0), q.getString(1), q.getLong(2), q.getLong(3), q.getLong(4), q.getBlob(5) ?: ByteArray(0), q.getString(6), q.getLong(7), q.getString(8).orEmpty())
        out
    }

    private fun put(c: Context, card: String, rel: String, modified: Long, made: MemoryCard.Made, place: String, state: String, batch: Long) {
        db(c).insertWithOnConflict("kept", null, ContentValues().apply {
            put("card", card); put("place", place); put("rel", rel); put("size", made.file.length()); put("modified", modified); put("cardtime", made.file.lastModified())
            put("sha", made.sha); put("state", state); put("batch", batch); put("kind", CardRules.kind(rel)?.name.orEmpty()); put("checked", System.currentTimeMillis())
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }
    private fun forget(c: Context, card: String, place: String) { db(c).delete("kept", "card = ? AND place = ?", arrayOf(card, place)) }

    /** Something was copied or moved to the card, by itself or because they asked. */
    fun noted(c: Context, card: MemoryCard.Card, rel: String, modified: Long, made: MemoryCard.Made, moved: Boolean, batch: Long) =
        put(c, card.id, rel, modified, made, made.file.path.removePrefix(card.dir.path).trimStart('/'), if (moved) MOVED else COPY, if (moved) batch else 0)

    /** It is back on the phone at the user's wish: it stays there from now on, and things like it are moved less. */
    fun fetched(c: Context, card: MemoryCard.Card, place: String, rel: String) {
        val was = rows(c, "card = ? AND place = ?", card.id, place).firstOrNull()
        forget(c, card.id, place)
        db(c).insertWithOnConflict("stay", null, ContentValues().apply { put("rel", rel); put("kind", was?.kind.orEmpty()) }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** Where things on the card came from, by their place on it. */
    fun origins(c: Context, card: String): Map<String, Row> = rows(c, "card = ? AND state = ?", card, MOVED).associateBy { it.place }

    /** The last lot that was moved. */
    fun lastMove(c: Context, card: String): List<Row> = rows(c, "card = ? AND state = ? AND batch = (SELECT MAX(batch) FROM kept WHERE card = ? AND state = ?)", card, MOVED, card, MOVED)

    // ---------------------------------------------------------------- what it knows about the files

    /** What the phone has already read in photos and documents. Loaded once per job. */
    class Known(private val c: Context) {
        private val photos = HashMap<String, Triple<Boolean, Boolean, Long>>()      // private, people, taken
        private val papers = HashMap<String, Pair<Boolean, String>>()               // private, the beginning of its text
        private val fresh = HashMap<String, Boolean>()
        val shots = ArrayList<KeepRules.Shot>()
        init {
            PhotoIndex.each(c) { path, taken, place, labels, text ->
                photos[path] = Triple(KeepRules.private(File(path).name, text), KeepRules.people(labels), taken)
                // only what a camera took: screenshots and downloads are no outing
                if (("/DCIM/" in path && "/Screenshots/" !in path) || "/Photos/" in path) shots += KeepRules.Shot(taken, place.split(", ").filter { it.isNotBlank() })
            }
            DocIndex.each(c) { path, text -> papers[path] = (KeepRules.private(File(path).name, text) || (text.isBlank() && DocText.ext(File(path)) !in DocText.IMAGES)) to text.take(8_000) }
        }
        fun people(f: File) = photos[f.path]?.second == true
        fun text(f: File) = papers[f.path]?.second.orEmpty()
        fun taken(f: File) = photos[f.path]?.third ?: f.lastModified()

        /** Null: nobody has looked inside yet, so it can't be told. */
        fun private(f: File): Boolean? {
            val e = DocText.ext(f)
            if (KeepRules.private(f.name, "")) return true
            papers[f.path]?.let { if (it.first) return true }
            if (e in DocText.IMAGES) return photos[f.path]?.first ?: papers[f.path]?.first ?: fresh[f.path] ?: if (f.length() < 15_000) false else null
            return if (DocText.readable(f)) papers[f.path]?.first else false
        }
        /** Reads a picture now if need be. A document that hasn't been read is left for another night. */
        suspend fun look(f: File): Boolean {
            private(f)?.let { return it }
            if (DocText.ext(f) !in DocText.IMAGES) return true
            return KeepRules.private(f.name, PhotoIndex.readText(f.path)).also { fresh[f.path] = it }
        }
    }

    /**
     * Where files belong on the card: photos and videos by trip, big day or month, papers by what they are about and the set they belong to.
     * What is on the card already counts too, so that something moved later ends up with its companions.
     */
    class Shelves(c: Context, card: MemoryCard.Card, private val known: Known, things: List<Thing>) {
        private val events = KeepRules.events(known.shots)
        private val sets: Map<String, String>
        private val rooms = HashMap<String, String>()
        init {
            val there = origins(c, card.id).values
            // "Documents/Study/Biology module/x.pdf": that set has its folder
            there.forEach { r -> val d = r.place.split('/'); if (d.size == 4 && d[0] == "Documents" && KeepRules.paper(d[3])) rooms[d[2]] = d[1] }
            fun loose(rel: String) = KeepRules.paper(rel) && !KeepRules.ownFolder(rel)
            val papers = things.filter { loose(it.rel) && known.private(it.file) == false }
            sets = KeepRules.sets(papers.map { it.file.name } + there.filter { loose(it.rel) }.map { it.rel.substringAfterLast('/') })
            papers.groupBy { sets[it.file.name] }.forEach { (set, l) -> if (set != null) rooms.getOrPut(set) { KeepRules.topic(l.map { it.file.name to known.text(it.file) }) } }
        }

        /** The trip or set it belongs to; blank: none. */
        fun set(f: File, rel: String): String = when (CardRules.kind(rel)) {
            CardRules.Kind.PHOTOS, CardRules.Kind.VIDEOS -> KeepRules.event(events, known.taken(f))
            else -> if (KeepRules.paper(rel)) sets[f.name].orEmpty() else ""
        }

        fun place(f: File, rel: String): String {
            val kind = CardRules.kind(rel) ?: return rel
            val t = Calendar.getInstance().apply { timeInMillis = known.taken(f) }
            val set = sets[f.name]
            val paper = if (set != null) (rooms[set] ?: "Other") + "/" + set else KeepRules.topic(f.name, known.text(f))
            return KeepRules.file(rel, kind, t.get(Calendar.YEAR), t.get(Calendar.MONTH) + 1, KeepRules.event(events, known.taken(f)), paper)
        }
    }

    // ---------------------------------------------------------------- when

    private fun free() = StatFs(phone.path).availableBytes
    private fun total() = StatFs(phone.path).totalBytes

    /** Once a day, how much is free; that tells how fast the phone fills up. */
    private fun sample(c: Context) {
        val day = System.currentTimeMillis() / DAY; val s = samples(c)
        if (s.lastOrNull()?.first != day) p(c).edit().putString("free", (s + (day to free())).takeLast(30).joinToString(",") { "${it.first}:${it.second}" }).apply()
    }
    private fun samples(c: Context) = p(c).getString("free", "").orEmpty().split(',').mapNotNull { x -> x.split(':').takeIf { it.size == 2 }?.let { (a, b) -> (a.toLongOrNull() ?: return@let null) to (b.toLongOrNull() ?: return@let null) } }

    /** Called now and then in the background; works when the phone is on the charger and not in use. */
    fun tick(c: Context) {
        val app = c.applicationContext
        scope.launch { runCatching {
            sample(app)
            if (!on(app) || !Capability.FILES.granted(app) || MemoryCard.work.value.running) return@runCatching
            val card = MemoryCard.card(app)
            missing(app, card)
            if (card == null || MemoryCard.bad(app, card) != null) return@runCatching
            val now = System.currentTimeMillis()
            if (!app.getSystemService(BatteryManager::class.java).isCharging || app.getSystemService(PowerManager::class.java).isInteractive) return@runCatching
            if (KeepRules.due(now, p(app).getLong("last", 0), p(app).getLong("held", 0), KeepRules.critical(free(), total()), MemoryCard.paused(app, card))) go(app)
        } }
    }

    /** The "Do it now" button and the nightly run. */
    fun go(c: Context, now: Boolean = false): String {
        val app = c.applicationContext
        if (now) { val k = MemoryCard.card(app) ?: return MemoryCard.NONE; MemoryCard.bad(app, k)?.let { return "This card failed its test. $it" } }
        p(app).edit().putLong("last", System.currentTimeMillis()).apply()
        return MemoryCard.begin(app, "Looking after your storage", auto = true) {
            try { night(app) } finally {
                val t = System.currentTimeMillis()
                p(app).edit().putLong("last", t).apply { if (MemoryCard.byUser) putLong("held", t + 12 * 3_600_000L) }.apply()
            }
        }
    }

    /** The card with their files on it is gone: say so once, after a second look (it may only be starting up). */
    private fun missing(c: Context, card: MemoryCard.Card?) {
        val q = p(c); val now = System.currentTimeMillis()
        if (card != null) { q.edit().putString("card", card.id).remove("gone").remove("told").apply(); return }
        val id = q.getString("card", null) ?: return
        if (q.getBoolean("told", false)) return
        val since = q.getLong("gone", 0)
        if (since == 0L) { q.edit().putLong("gone", now).apply(); return }
        if (now - since < 10 * 60_000L) return
        val n = rows(c, "card = ? AND state = ?", id, MOVED).size
        q.edit().putBoolean("told", true).apply()
        if (n > 0) Duplicates.notifyCleaned(c, "Memory card missing", "I can't find the memory card. $n of your files are only on it, so keep it safe and put it back.")
    }

    // ---------------------------------------------------------------- the work

    class Thing(val file: File, val rel: String, val kind: CardRules.Kind)

    /** Returns what is worth telling; blank if all went as usual. */
    private suspend fun night(c: Context): String {
        val k = MemoryCard.card(c) ?: return ""
        if (MemoryCard.paused(c, k)) return testAndGoOn(c, k)      // the test fills the card: nothing else fits until it's done
        val told = ArrayList<String>()
        val tested = CardRules.proven(MemoryCard.tested(c, k), k.total)
        var need = need(c)
        if (need > 0 && tested) {
            // junk first, so that it never gets to the card
            if (Duplicates.autoEnabled(c)) runCatching { Duplicates.clean(c, null, 1024, auto = true) }
            if (SmartClean.enabled(c)) runCatching { SmartClean.run(c) }
            need = need(c)
        }
        val known = Known(c)
        var things = things()
        if (need > 0 && tested && !MemoryCard.stopping) { told += move(c, k, known, things, need); things = things() }
        if (!MemoryCard.stopping) backUp(c, k, known, things)
        if (!MemoryCard.stopping) check(c, k)?.let { told += it }
        if (!tested && !MemoryCard.stopping && MemoryCard.bad(c, k) == null) told += testAndGoOn(c, k)
        return told.filter { it.isNotBlank() }.joinToString(" ")
    }

    /** Once the card has proved itself, there is no reason to wait another night. */
    private suspend fun testAndGoOn(c: Context, k: MemoryCard.Card): String {
        val r = MemoryCard.trial(c, k, 0, quiet = true)
        return if (!MemoryCard.stopping && CardRules.proven(MemoryCard.tested(c, k), k.total)) "$r ${night(c)}" else r
    }

    private fun need(c: Context) = KeepRules.need(free(), total(), KeepRules.perDay(samples(c)))

    fun things(): List<Thing> {
        val out = ArrayList<Thing>(); val before = System.currentTimeMillis() - 5 * 60_000L
        MemoryCard.walk(phone) { f ->
            val r = MemoryCard.rel(phone, f)
            val kind = CardRules.kind(r)
            if (kind != null && !KeepRules.junk(f.name) && f.length() > 0 && f.lastModified() < before) out += Thing(f, r, kind)
        }
        return out
    }

    private suspend fun backUp(c: Context, k: MemoryCard.Card, known: Known, things: List<Thing>) {
        val have = rows(c, "card = ? AND state = ?", k.id, COPY).associateBy { it.rel }
        val kinds = listOf(CardRules.Kind.PHOTOS, CardRules.Kind.DOCUMENTS, CardRules.Kind.VIDEOS)
        val todo = things.filter { t -> (t.kind in kinds || (t.kind == CardRules.Kind.DOWNLOADS && KeepRules.paper(t.rel))) && have[t.rel].let { it == null || it.size != t.file.length() || it.modified != t.file.lastModified() } }
            .sortedWith(compareBy<Thing> { kinds.indexOf(it.kind).let { n -> if (n < 0) 1 else n } }.thenByDescending { it.file.lastModified() })
        val root = File(k.dir, CardRules.BACKUP)
        root.mkdirs(); runCatching { File(root, ".nomedia").createNewFile() }
        var held = 0
        for ((i, t) in todo.withIndex()) {
            if (MemoryCard.stopping) break
            if ((MemoryCard.card(c) ?: throw IOException("the memory card was taken out")).free < t.file.length() + 2 * GB) break
            if (known.look(t.file)) { held++; continue }
            val time = t.file.lastModified()
            val made = attempt(c) { MemoryCard.copy(t.file, File(root, t.rel)) } ?: continue
            noted(c, k, t.rel, time, made, moved = false, batch = 0)
            MemoryCard.show(c, "Backing up: ${i + 1} of ${todo.size}", (i + 1f) / todo.size)
        }
        p(c).edit().putInt("held_back", held).apply()
    }

    private suspend fun move(c: Context, k: MemoryCard.Card, known: Known, things: List<Thing>, need: Long): String {
        val now = System.currentTimeMillis()
        val stars = MemoryCard.stars(c); val prot = SmartClean.protectedFolders(c).map { it.lowercase() + "/" }
        val stay = HashSet<String>(); val back = HashMap<CardRules.Kind, Int>()
        db(c).rawQuery("SELECT rel, kind FROM stay", null).use { q -> while (q.moveToNext()) {
            stay += q.getString(0); CardRules.Kind.entries.firstOrNull { it.name == q.getString(1) }?.let { back[it] = (back[it] ?: 0) + 1 } } }
        val can = things.filter { t -> t.file.path !in stars && t.rel !in stay && prot.none { t.rel.lowercase().startsWith(it) } && known.private(t.file) != true }.associateBy { it.rel }
        val shelves = Shelves(c, k, known, things)
        val items = can.values.map { t -> KeepRules.Item(t.rel, t.kind, t.file.length(), ((now - maxOf(t.file.lastModified(), 0)) / DAY).toInt(), known.people(t.file), shelves.set(t.file, t.rel)) }
        // a little more than needed: some turn out to be private once they are read
        val picks = KeepRules.choose(items, need + need / 5, back, KeepRules.critical(free(), total()))
        var set = ""
        val copies = rows(c, "card = ? AND state = ?", k.id, COPY).associateBy { it.rel }
        val seen = ArrayList<String>(); var n = 0; var bytes = 0L
        for (i in picks) {
            // enough, but a trip or a set that was begun is finished
            if (MemoryCard.stopping || (bytes >= need && (i.set.isEmpty() || i.set != set))) break
            val t = can[i.rel] ?: continue
            if ((MemoryCard.card(c) ?: throw IOException("the memory card was taken out")).free < t.file.length() + 2 * GB) break
            if (known.look(t.file)) continue
            val len = t.file.length(); val time = t.file.lastModified()
            val to = File(k.dir, shelves.place(t.file, t.rel))
            val made = attempt(c) { promote(c, k, copies[t.rel], t, to) ?: MemoryCard.copy(t.file, to) } ?: continue
            noted(c, k, t.rel, time, made, moved = true, batch = now)
            // changed in the meantime: the newer one stays
            if (t.file.length() != len || t.file.lastModified() != time || !t.file.delete()) { made.file.delete(); forget(c, k.id, MemoryCard.rel(k.dir, made.file)); continue }
            seen += made.file.path; seen += t.file.path; n++; bytes += len; set = i.set
            MemoryCard.show(c, "Making room: ${size(bytes)} of ${size(need)}", bytes.toFloat() / need)
            if (seen.size >= 200) { MediaScannerConnection.scanFile(c, seen.toTypedArray(), null, null); seen.clear() }
        }
        if (seen.isNotEmpty()) MediaScannerConnection.scanFile(c, seen.toTypedArray(), null, null)
        val short = !MemoryCard.stopping && bytes < need && KeepRules.critical(free(), total())
        p(c).edit().putBoolean("short", short).apply()
        return (if (n > 0) "Your phone was getting full, so I moved $n file${if (n == 1) "" else "s"} (${size(bytes)}) to the memory card, sorted into folders. It has ${size(free())} free now. Say “put that back” to undo it." else "") +
            (if (short) " The phone is still very full and there's nothing more I can move. Apps or WhatsApp may be taking the space." else "")
    }

    /** It is in the backup already: that copy, read again and still the same, only has to change folders. */
    private suspend fun promote(c: Context, k: MemoryCard.Card, row: Row?, t: Thing, to: File): MemoryCard.Made? {
        if (row == null || row.size != t.file.length() || row.modified != t.file.lastModified()) return null
        val from = File(k.dir, row.place)
        if (!from.isFile || from.length() != row.size) return null
        val sha = MemoryCard.hash(t.file)
        if (!MemoryCard.hash(from).contentEquals(sha)) return null
        val dir = to.parentFile ?: return null
        if (!dir.isDirectory && !dir.mkdirs()) return null
        val dest = File(dir, CardRules.other(to.name) { File(dir, it).exists() })
        if (!from.renameTo(dest)) return null
        forget(c, k.id, row.place)
        return MemoryCard.Made(dest, sha)
    }

    /** One file that can't be read is no reason to give up; a card that has gone is. */
    private suspend fun attempt(c: Context, run: suspend () -> MemoryCard.Made?): MemoryCard.Made? =
        try { run() } catch (e: IOException) { if (MemoryCard.card(c) == null) throw IOException("the memory card was taken out"); null }

    /** Reads some of what is on the card again, what was looked at longest ago first. Not null: the card is going bad. */
    private suspend fun check(c: Context, k: MemoryCard.Card): String? {
        var bytes = 0L; var n = 0
        val week = System.currentTimeMillis() - 7 * DAY
        for (r in rows(c, "card = ? AND checked < ? ORDER BY checked LIMIT 300", k.id, week.toString())) {
            if (MemoryCard.stopping || bytes > 3 * GB) break
            val f = File(k.dir, r.place)
            if (!f.isFile) { if (MemoryCard.card(c) != null) forget(c, k.id, r.place); continue }       // the user removed it
            val same = f.length() == r.size && f.lastModified() == r.cardTime
            val sha = try { MemoryCard.hash(f) } catch (e: IOException) { if (MemoryCard.card(c) == null) throw IOException("the memory card was taken out"); null }
            if (sha == null || (same && !sha.contentEquals(r.sha))) {
                val lost = "a file on it can no longer be read as it was: ${r.place}"
                MemoryCard.markBad(c, k, lost)
                return "⚠ Your memory card may be failing: $lost. I've stopped using it. Copy what you need from it to a computer soon."
            }
            // changed by the user, or fine
            db(c).update("kept", ContentValues().apply { put("checked", System.currentTimeMillis()); if (!same) { put("sha", sha); put("size", f.length()); put("cardtime", f.lastModified()) } },
                "card = ? AND place = ?", arrayOf(k.id, r.place))
            bytes += f.length(); n++
            MemoryCard.show(c, "Checking the card: $n files", 0f)
        }
        return null
    }

    // ---------------------------------------------------------------- telling

    /** Will it deal with a full phone by itself? */
    fun handles(c: Context) = on(c) && MemoryCard.card(c)?.let { MemoryCard.bad(c, it) == null && CardRules.proven(MemoryCard.tested(c, it), it.total) } == true && !p(c).getBoolean("short", false)

    fun line(c: Context): String {
        val k = MemoryCard.card(c) ?: return ""
        val s = StringBuilder()
        db(c).rawQuery("SELECT state, COUNT(*), SUM(size) FROM kept WHERE card = ? GROUP BY state", arrayOf(k.id)).use { q -> while (q.moveToNext()) {
            s.append(if (q.getString(0) == COPY) "Backed up: " else "Moved here: ").append(q.getInt(1)).append(" files, ").append(size(q.getLong(2))).append(". ") } }
        p(c).getInt("held_back", 0).let { if (it > 0) s.append("Kept off the card as private or not read yet: $it. ") }
        s.append(KeepRules.forecast(free(), KeepRules.perDay(samples(c))))
        if (on(c) && !CardRules.proven(MemoryCard.tested(c, k), k.total)) s.append(" It can move files once the card has passed the full test, which it runs at night on the charger.")
        return s.toString().trim()
    }
}
