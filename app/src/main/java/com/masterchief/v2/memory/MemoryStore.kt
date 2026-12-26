package com.masterchief.v2.memory

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.masterchief.v2.ai.ChatMessage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Cortana's long-term memory, kept only on the phone:
 *  - memories: durable facts about the user (people, preferences, routines, dates…)
 *  - chat: every message, so past conversations survive restarts and can be searched
 *  - plays: music the user listened to (for taste and habits)
 */
object MemoryStore {

    enum class Category(val label: String) {
        PROFILE("About you"), PERSON("People"), PREFERENCE("Preferences"), ROUTINE("Routines & habits"),
        DATE("Important dates"), WORK("Work & studies"), MONEY("Money"), HEALTH("Health"), OTHER("Other");

        companion object {
            fun of(s: String?) = entries.firstOrNull { it.name.equals(s?.trim(), true) || it.label.equals(s?.trim(), true) } ?: OTHER
        }
    }

    data class Memory(val id: Long, val category: Category, val subject: String, val fact: String, val updated: Long, val source: String)

    private class Db(context: Context) : SQLiteOpenHelper(context, "memory.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE memory(id INTEGER PRIMARY KEY AUTOINCREMENT, category TEXT, subject TEXT, fact TEXT, created INTEGER, updated INTEGER, source TEXT)")
            db.execSQL("CREATE VIRTUAL TABLE memfts USING fts4(subject, fact, tokenize=porter)")
            db.execSQL("CREATE TABLE chat(id INTEGER PRIMARY KEY AUTOINCREMENT, persona TEXT, user INTEGER, text TEXT, meta TEXT, images TEXT, time INTEGER)")
            db.execSQL("CREATE INDEX chat_p ON chat(persona, id)")
            db.execSQL("CREATE VIRTUAL TABLE chatfts USING fts4(text, tokenize=porter)")
            db.execSQL("CREATE TABLE plays(id INTEGER PRIMARY KEY AUTOINCREMENT, time INTEGER, app TEXT, title TEXT, artist TEXT, album TEXT)")
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}
    }

    @Volatile private var db: Db? = null
    private fun db(context: Context) = db ?: synchronized(this) { db ?: Db(context.applicationContext).also { db = it } }

    /** Bumps whenever memories change (the Memory panel listens). */
    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version.asStateFlow()
    private fun changed() { _version.value++ }

    // ---------------- memories ----------------

    private fun row(c: android.database.Cursor) =
        Memory(c.getLong(0), Category.of(c.getString(1)), c.getString(2).orEmpty(), c.getString(3).orEmpty(), c.getLong(4), c.getString(5).orEmpty())

    private const val COLS = "id, category, subject, fact, updated, source"

    fun add(context: Context, category: Category, subject: String, fact: String, source: String): Long {
        val clean = fact.trim()
        if (clean.isEmpty()) return -1
        // Same fact already known? Refresh it instead of duplicating.
        all(context).firstOrNull { it.fact.equals(clean, true) }?.let { update(context, it.id, clean, category, subject); return it.id }
        val d = db(context).writableDatabase
        val now = System.currentTimeMillis()
        val id = d.insert("memory", null, ContentValues().apply {
            put("category", category.name); put("subject", subject.trim()); put("fact", clean)
            put("created", now); put("updated", now); put("source", source)
        })
        if (id > 0) d.insert("memfts", null, ContentValues().apply { put("docid", id); put("subject", subject); put("fact", clean) })
        changed()
        return id
    }

    fun update(context: Context, id: Long, fact: String, category: Category? = null, subject: String? = null) {
        val d = db(context).writableDatabase
        val cv = ContentValues().apply {
            put("fact", fact.trim()); put("updated", System.currentTimeMillis())
            category?.let { put("category", it.name) }; subject?.let { put("subject", it.trim()) }
        }
        d.update("memory", cv, "id = ?", arrayOf(id.toString()))
        d.delete("memfts", "docid = ?", arrayOf(id.toString()))
        get(context, id)?.let { m -> d.insert("memfts", null, ContentValues().apply { put("docid", id); put("subject", m.subject); put("fact", m.fact) }) }
        changed()
    }

    fun delete(context: Context, id: Long) {
        val d = db(context).writableDatabase
        d.delete("memory", "id = ?", arrayOf(id.toString()))
        d.delete("memfts", "docid = ?", arrayOf(id.toString()))
        changed()
    }

    fun eraseAll(context: Context) {
        val d = db(context).writableDatabase
        d.execSQL("DELETE FROM memory"); d.execSQL("DELETE FROM memfts")
        FollowUps.forgetAll(context)
        Care.forgetAll(context)
        com.masterchief.v2.drive.Parking.forget(context)
        changed()
    }

    fun get(context: Context, id: Long): Memory? =
        db(context).readableDatabase.rawQuery("SELECT $COLS FROM memory WHERE id = ?", arrayOf(id.toString())).use { if (it.moveToFirst()) row(it) else null }

    fun all(context: Context): List<Memory> =
        db(context).readableDatabase.rawQuery("SELECT $COLS FROM memory ORDER BY updated DESC", null).use { c ->
            buildList { while (c.moveToNext()) add(row(c)) }
        }

    fun count(context: Context): Int =
        db(context).readableDatabase.rawQuery("SELECT COUNT(*) FROM memory", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    private fun terms(q: String) = q.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 3 && it !in STOP }.distinct().take(12)

    /** Memories related to [query] (any word matches), best first. */
    fun search(context: Context, query: String, limit: Int): List<Memory> {
        val t = terms(query)
        if (t.isEmpty()) return emptyList()
        return runCatching {
            db(context).readableDatabase.rawQuery(
                "SELECT m.id, m.category, m.subject, m.fact, m.updated, m.source FROM memfts JOIN memory m ON m.id = memfts.docid WHERE memfts MATCH ? LIMIT 60",
                arrayOf(t.joinToString(" OR ") { "$it*" })
            ).use { c -> buildList { while (c.moveToNext()) add(row(c)) } }
        }.getOrDefault(emptyList())
            .sortedByDescending { m -> t.count { it in "${m.subject} ${m.fact}".lowercase() } }
            .take(limit)
    }

    /**
     * What Cortana should keep in mind for this message: everything about the user's profile,
     * memories related to the message, and the most recent ones.
     */
    fun contextFor(context: Context, message: String): String {
        val all = runCatching { all(context) }.getOrDefault(emptyList())
        if (all.isEmpty()) return ""
        val picked = LinkedHashMap<Long, Memory>()
        all.filter { it.category == Category.PROFILE }.take(15).forEach { picked[it.id] = it }
        search(context, message, 14).forEach { picked[it.id] = it }
        all.filter { it.category == Category.PERSON }.take(8).forEach { picked.putIfAbsent(it.id, it) }
        all.take(6).forEach { picked.putIfAbsent(it.id, it) }
        return picked.values.take(40).joinToString("\n") { "- [${it.category.label}] ${it.fact}" }
    }

    // ---------------- chat history ----------------

    fun saveMessage(context: Context, persona: String, m: ChatMessage) {
        runCatching {
            val d = db(context).writableDatabase
            val id = d.insert("chat", null, ContentValues().apply {
                put("persona", persona); put("user", if (m.fromUser) 1 else 0); put("text", m.text)
                put("meta", m.meta); put("images", m.images.joinToString("\n")); put("time", System.currentTimeMillis())
            })
            if (id > 0) d.insert("chatfts", null, ContentValues().apply { put("docid", id); put("text", m.text) })
        }
    }

    fun recentMessages(context: Context, persona: String, n: Int): List<ChatMessage> = runCatching {
        db(context).readableDatabase.rawQuery(
            "SELECT user, text, meta, images, time FROM chat WHERE persona = ? ORDER BY id DESC LIMIT $n", arrayOf(persona)
        ).use { c ->
            buildList {
                while (c.moveToNext()) add(ChatMessage(c.getInt(0) == 1, c.getString(1).orEmpty(), c.getString(2), c.getString(3).orEmpty().split('\n').filter { it.isNotBlank() }, time = c.getLong(4)))
            }.reversed()
        }
    }.getOrDefault(emptyList())

    /** What was said since [since], both ways, oldest first. */
    fun chatSince(context: Context, since: Long, limit: Int): List<String> = runCatching {
        db(context).readableDatabase.rawQuery("SELECT time, persona, user, text FROM chat WHERE time >= ? ORDER BY id DESC LIMIT $limit", arrayOf(since.toString())).use { c ->
            buildList {
                while (c.moveToNext()) add((if (c.getInt(2) == 1) "User" else c.getString(1).lowercase().replaceFirstChar { it.uppercase() }) + ": " + c.getString(3).orEmpty().replace('\n', ' ').take(300))
            }.reversed()
        }
    }.getOrDefault(emptyList())

    /** Only the user's own words since [since], newest last: when, whether it was a web search, and what. */
    fun userSaid(context: Context, since: Long, limit: Int): List<Triple<Long, Boolean, String>> = runCatching {
        db(context).readableDatabase.rawQuery(
            "SELECT time, persona, text FROM chat WHERE time >= ? AND user = 1 AND text NOT LIKE 'Scheduled job %' ORDER BY id DESC LIMIT $limit", arrayOf(since.toString())
        ).use { c -> buildList { while (c.moveToNext()) add(Triple(c.getLong(0), c.getString(1) == "WEB", c.getString(2).orEmpty().removePrefix("(searched on the Web page) "))) }.reversed() }
    }.getOrDefault(emptyList())

    fun chatCount(context: Context): Int =
        db(context).readableDatabase.rawQuery("SELECT COUNT(*) FROM chat", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    fun eraseChats(context: Context) {
        val d = db(context).writableDatabase
        d.execSQL("DELETE FROM chat"); d.execSQL("DELETE FROM chatfts")
        FollowUps.forgetSelf(context)
        Care.forgetChats(context)
        changed()
    }

    private val fmt = SimpleDateFormat("EEE d MMM yyyy HH:mm", Locale.getDefault())

    /** Past messages mentioning [query], with when they were said. */
    fun searchChats(context: Context, query: String, limit: Int): String {
        val t = terms(query)
        if (t.isEmpty()) return "Give some keywords to search past conversations."
        return runCatching {
            db(context).readableDatabase.rawQuery(
                "SELECT c.time, c.persona, c.user, c.text FROM chatfts JOIN chat c ON c.id = chatfts.docid WHERE chatfts MATCH ? AND c.meta IS NOT 'error' ORDER BY c.time DESC LIMIT $limit",
                arrayOf(t.joinToString(" OR ") { "$it*" })
            ).use { c ->
                buildList {
                    while (c.moveToNext()) {
                        val who = if (c.getInt(2) == 1) "User" else c.getString(1).lowercase().replaceFirstChar { it.uppercase() }
                        add("[${fmt.format(Date(c.getLong(0)))}] $who: ${c.getString(3).replace('\n', ' ').take(400)}")
                    }
                }
            }
        }.getOrDefault(emptyList()).let { if (it.isEmpty()) "Nothing in past conversations matches." else it.joinToString("\n") }
    }

    // ---------------- music ----------------

    @Volatile private var lastPlay: String? = null
    @Volatile private var lastPlayAt = 0L

    fun logPlay(context: Context, app: String, title: String, artist: String, album: String) {
        if (title.isBlank()) return
        val key = "$title|$artist"
        val now = System.currentTimeMillis()
        if (key == lastPlay && now - lastPlayAt < 20 * 60_000) return
        lastPlay = key; lastPlayAt = now
        runCatching {
            db(context).writableDatabase.insert("plays", null, ContentValues().apply {
                put("time", now); put("app", app); put("title", title.take(200)); put("artist", artist.take(200)); put("album", album.take(200))
            })
        }
    }

    data class Play(val time: Long, val app: String, val title: String, val artist: String)

    fun plays(context: Context, since: Long): List<Play> = runCatching {
        db(context).readableDatabase.rawQuery("SELECT time, app, title, artist FROM plays WHERE time >= ? ORDER BY time DESC", arrayOf(since.toString())).use { c ->
            buildList { while (c.moveToNext()) add(Play(c.getLong(0), c.getString(1).orEmpty(), c.getString(2).orEmpty(), c.getString(3).orEmpty())) }
        }
    }.getOrDefault(emptyList())

    fun playCount(context: Context): Int = runCatching {
        db(context).readableDatabase.rawQuery("SELECT COUNT(*) FROM plays", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }
    }.getOrDefault(0)

    private val STOP = setOf("the", "and", "you", "your", "what", "when", "where", "who", "how", "can", "please", "for", "with", "this", "that", "have", "has", "are", "was", "about", "from", "tell", "know", "remember", "cortana", "chief", "master")
}
