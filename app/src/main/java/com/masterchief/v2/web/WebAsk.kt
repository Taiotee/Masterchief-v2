package com.masterchief.v2.web

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.masterchief.v2.SpartanApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One question and its online answer, as shown in the Web area and the Command center. */
data class WebEntry(
    val question: String,
    val files: List<String> = emptyList(),
    val answer: String? = null,
    val sources: List<Source> = emptyList(),
    val via: String = "",
    val error: String? = null,
    val time: Long = System.currentTimeMillis(),
)

/** The online-answers conversation shared by the Web tab and the Command center (kept between visits). */
object WebAsk {
    private const val PREFS = "web_thread"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _thread = MutableStateFlow<List<WebEntry>>(emptyList())
    private val _busy = MutableStateFlow(false)
    private var job: Job? = null
    private var loaded = false

    val thread: StateFlow<List<WebEntry>> get() { load(); return _thread }
    val busy: StateFlow<Boolean> = _busy

    private fun ctx(): Context = SpartanApp.instance

    fun ask(question: String, files: List<Attachment> = emptyList()) {
        load()
        val q = question.trim().ifBlank { if (files.isNotEmpty()) "Tell me about this file: what it is, the key points, and anything I should know or check." else return }
        if (_busy.value) return
        val history = _thread.value.filter { it.answer != null }.map { Turn(it.question, it.answer!!) }
        _thread.value = _thread.value + WebEntry(q, files.map { it.name })
        _busy.value = true
        runCatching { SpartanApp.instance.sounds.play(com.masterchief.v2.sound.Sfx.TICK, 0.4f) }
        job = scope.launch {
            val done = try {
                val a = withContext(Dispatchers.IO) { Web.ask(ctx(), q, history, files = files) }   // reading files must not hold up the screen
                WebEntry(q, files.map { it.name }, a.text, a.sources, a.via)
            } catch (e: kotlinx.coroutines.CancellationException) {
                WebEntry(q, files.map { it.name }, error = "Stopped.")
            } catch (e: Exception) {
                WebEntry(q, files.map { it.name }, error = e.message ?: "Couldn't get an answer")
            } catch (e: Error) {
                com.masterchief.v2.update.CrashWatch.caught(e)
                WebEntry(q, files.map { it.name }, error = if (files.isEmpty()) "Something went wrong. Please try again." else "That was too much for the phone's memory. Try one file at a time, or a smaller one.")
            }
            _thread.value = _thread.value.dropLast(1) + done
            _busy.value = false
            save()
            remember(done)
            files.forEach { runCatching { it.file.delete() } }
        }
    }

    fun stop() { job?.cancel() }

    /** Kept with the past conversations, so Cortana and Chief can still find it after the page is cleared ("Erase chat history" removes it). */
    private fun remember(e: WebEntry) {
        val answer = e.answer ?: return
        scope.launch(Dispatchers.IO) {
            val sources = e.sources.take(4).joinToString("; ") { "${it.title} ${it.url}" }
            com.masterchief.v2.memory.MemoryStore.saveMessage(ctx(), "WEB", com.masterchief.v2.ai.ChatMessage(true, "(searched on the Web page) ${e.question}"))
            com.masterchief.v2.memory.MemoryStore.saveMessage(ctx(), "WEB", com.masterchief.v2.ai.ChatMessage(false, answer.take(6_000) + (if (sources.isEmpty()) "" else "\nSources: $sources")))
        }
    }

    // ---------------- for Cortana and Chief

    /** The latest searches with the start of their results, for their instructions; "" when there are none today. */
    fun recent(): String = WebRules.recent(thread.value.map { WebRules.Search(it.question, it.answer, it.time) }, System.currentTimeMillis())

    /** Puts [question] on the Web page and waits for its answer. Stopping the job stops the search too. */
    suspend fun askFor(question: String): String = withContext(Dispatchers.Main) {
        load()
        if (question.isBlank()) return@withContext "Missing question."
        if (_busy.value) return@withContext "NOT ASKED: the Web page is still working on “${_thread.value.lastOrNull()?.question.orEmpty().take(120)}”. Tell the user, or try again in a moment."
        ask(question)
        val mine = job
        try {
            if (withTimeoutOrNull(120_000L) { mine?.join(); true } == null)
                return@withContext "The question is on the Web page, but the answer is taking long. It will appear there."
        } catch (e: kotlinx.coroutines.CancellationException) {
            mine?.cancel(); throw e
        }
        _thread.value.lastOrNull()?.let { WebRules.entry(it.question, it.files, it.answer, it.sources.map { s -> s.title to s.url }, it.error, 7_000) } ?: "The Web page was cleared before the answer came."
    }

    /** What is on the Web page now, newest last. */
    fun read(count: Int): String {
        val all = thread.value
        if (all.isEmpty()) return "The Web page is empty: nothing has been asked there."
        val l = all.takeLast(count)
        return "On the user's Web page (${all.size} question${if (all.size == 1) "" else "s"}${if (l.size < all.size) ", the last ${l.size} shown" else ""}, newest last):\n\n" +
            l.mapIndexed { i, e ->
                if (i == l.lastIndex && _busy.value && e.answer == null) "ASKED: ${e.question}\nStill searching."
                else WebRules.entry(e.question, e.files, e.answer, e.sources.map { s -> s.title to s.url }, e.error, 9_000 / l.size)
            }.joinToString("\n\n---\n\n")
    }

    fun clear() { stop(); _thread.value = emptyList(); save() }

    /** Copies a picked file into the cache so it can be read and sent. */
    suspend fun attach(c: Context, uri: Uri): Attachment? = withContext(Dispatchers.IO) {
        runCatching {
            val cr = c.contentResolver
            var name = "file"
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cur ->
                if (cur.moveToFirst()) cur.getString(0)?.let { name = it }
            }
            val mime = cr.getType(uri) ?: android.webkit.MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"
            val dir = File(c.cacheDir, "web_files").apply { mkdirs() }
            val out = File(dir, System.currentTimeMillis().toString() + "_" + name.replace(Regex("[^A-Za-z0-9._-]"), "_"))
            cr.openInputStream(uri)?.use { input -> out.outputStream().use { input.copyTo(it) } } ?: return@runCatching null
            if (out.length() > 40L * 1024 * 1024) { out.delete(); return@runCatching null }
            Attachment(name, mime, out)
        }.getOrNull()
    }

    private fun load() {
        if (loaded) return
        loaded = true
        val raw = runCatching { ctx().getSharedPreferences(PREFS, 0).getString("t", null) }.getOrNull() ?: return
        _thread.value = runCatching {
            val a = JSONArray(raw)
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                val src = o.optJSONArray("s") ?: JSONArray()
                val fl = o.optJSONArray("f") ?: JSONArray()
                WebEntry(
                    o.getString("q"), (0 until fl.length()).map { fl.getString(it) },
                    o.optString("a").ifBlank { null },
                    (0 until src.length()).map { j -> src.getJSONObject(j).let { Source(it.getString("t"), it.getString("u")) } },
                    o.optString("v"), o.optString("e").ifBlank { null }, o.optLong("d"),
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun save() {
        val a = JSONArray()
        _thread.value.takeLast(40).forEach { e ->
            a.put(JSONObject().apply {
                put("q", e.question); put("a", e.answer ?: ""); put("v", e.via); put("e", e.error ?: ""); put("d", e.time)
                put("f", JSONArray(e.files))
                put("s", JSONArray().apply { e.sources.take(12).forEach { put(JSONObject().put("t", it.title).put("u", it.url)) } })
            })
        }
        runCatching { ctx().getSharedPreferences(PREFS, 0).edit().putString("t", a.toString()).apply() }
    }
}
