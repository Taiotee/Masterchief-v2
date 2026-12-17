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
                val a = Web.ask(ctx(), q, history, files = files)
                WebEntry(q, files.map { it.name }, a.text, a.sources, a.via)
            } catch (e: kotlinx.coroutines.CancellationException) {
                WebEntry(q, files.map { it.name }, error = "Stopped.")
            } catch (e: Exception) {
                WebEntry(q, files.map { it.name }, error = e.message ?: "Couldn't get an answer")
            }
            _thread.value = _thread.value.dropLast(1) + done
            _busy.value = false
            save()
            files.forEach { runCatching { it.file.delete() } }
        }
    }

    fun stop() { job?.cancel() }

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
                    o.optString("v"), o.optString("e").ifBlank { null },
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun save() {
        val a = JSONArray()
        _thread.value.takeLast(40).forEach { e ->
            a.put(JSONObject().apply {
                put("q", e.question); put("a", e.answer ?: ""); put("v", e.via); put("e", e.error ?: "")
                put("f", JSONArray(e.files))
                put("s", JSONArray().apply { e.sources.take(12).forEach { put(JSONObject().put("t", it.title).put("u", it.url)) } })
            })
        }
        runCatching { ctx().getSharedPreferences(PREFS, 0).edit().putString("t", a.toString()).apply() }
    }
}
