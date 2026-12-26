package com.masterchief.v2.local

import android.content.Context
import com.masterchief.v2.phone.Apps
import com.masterchief.v2.update.Repo
import com.masterchief.v2.voice.WakeWord.ModelState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.lang.ref.SoftReference
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Spartan's own small AI on this phone: fetched once (23 MB), then it works without the internet and nothing said to it leaves the phone. */
internal object Brain {
    private const val FILE = "brain-1.bin"
    const val MB = 23
    private const val SIZE = 23_025_039L
    private const val SHA = "3ff12d724b170e0af09ccb877a5d83ccc80bf6e7dc51c23838b53dd70df1177a"

    private val _state = MutableStateFlow<ModelState?>(null)
    fun state(c: Context): StateFlow<ModelState?> {
        if (_state.value == null) _state.value = if (file(c).length() == SIZE) ModelState.Ready else ModelState.Missing
        return _state
    }
    private fun file(c: Context) = File(File(c.filesDir, "brain").apply { mkdirs() }, FILE)
    fun ready(c: Context) = state(c).value == ModelState.Ready

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** Goes on when the settings page is left. */
    fun start(c: Context) { scope.launch { download(c.applicationContext) } }

    /** Fetches it from Spartan's own repository. Only the exact file this version was tested with is accepted. */
    private suspend fun download(c: Context): Unit = withContext(Dispatchers.IO) {
        synchronized(this@Brain) {
            if (state(c).value is ModelState.Downloading || ready(c)) return@withContext
            _state.value = ModelState.Downloading(0f)
        }
        val part = File(c.cacheDir, "$FILE.part")
        try {
            val client = com.masterchief.v2.ai.Http.client.newBuilder().readTimeout(60, TimeUnit.SECONDS).callTimeout(0, TimeUnit.SECONDS).build()
            val sources = listOf(
                "${Repo.API}/contents/brain/$FILE?ref=main" to Repo.headers("application/vnd.github.raw"),
                "https://raw.githubusercontent.com/${Repo.OWNER_REPO}/main/brain/$FILE" to emptyMap(),
            )
            var problem = "Download failed"
            for ((url, head) in sources) {
                problem = try { fetch(client, url, head, part) ?: "" } catch (e: CancellationException) { throw e } catch (e: Exception) { "Download failed: ${e.message ?: "no connection"}" }
                if (problem.isEmpty()) break
            }
            if (problem.isNotEmpty()) { _state.value = ModelState.Failed(problem); return@withContext }
            part.copyTo(file(c), overwrite = true)
            net = null
            _state.value = ModelState.Ready
        } catch (e: CancellationException) {
            _state.value = ModelState.Missing; throw e
        } catch (e: Exception) {
            _state.value = ModelState.Failed(e.message ?: "Download failed")
        } finally {
            part.delete()
        }
    }

    /** What went wrong, or null when [to] holds the right file. */
    private fun fetch(client: okhttp3.OkHttpClient, url: String, head: Map<String, String>, to: File): String? {
        val sum = MessageDigest.getInstance("SHA-256")
        client.newCall(Request.Builder().url(url).apply { head.forEach { (k, v) -> header(k, v) } }.build()).execute().use { r ->
            if (!r.isSuccessful) return "Download failed (${r.code})"
            val input = r.body?.byteStream() ?: return "Empty download"
            to.outputStream().use { out ->
                val buf = ByteArray(64 * 1024); var got = 0L
                while (true) {
                    val n = input.read(buf); if (n < 0) break
                    out.write(buf, 0, n); sum.update(buf, 0, n); got += n
                    if (got > SIZE) return "That wasn't the right file"
                    _state.value = ModelState.Downloading((got.toFloat() / SIZE).coerceAtMost(0.99f))
                }
            }
        }
        return if (sum.digest().joinToString("") { "%02x".format(it) } == SHA) null else "The download came through damaged. Try again."
    }

    fun remove(c: Context) { net = null; file(c).delete(); _state.value = ModelState.Missing }

    // ---------------------------------------------------------------- using it

    /** Kept in memory only while there's room: loading it again takes about a second. */
    private var net: SoftReference<BrainNet>? = null
    @Synchronized private fun load(c: Context): BrainNet? {
        net?.get()?.let { return it }
        if (!ready(c)) return null
        return try { BrainNet(file(c).readBytes()).also { net = SoftReference(it) } } catch (e: Exception) { remove(c); null } catch (e: OutOfMemoryError) { null }
    }

    /** What [said] most likely asks for, or null when it isn't sure, or isn't installed. */
    fun understand(c: Context, said: String): Reflex.Hit? {
        val n = load(c) ?: return null
        return runCatching { BrainRules.understand(said, Apps.all(c).map { it.label }, n::choose) }.getOrNull()
    }

    /** For the "Try it" box: what it would do with [said], without doing it. */
    suspend fun wouldDo(c: Context, said: String): String = withContext(Dispatchers.Default) {
        val at = System.currentTimeMillis()
        val (how, hit) = Reflex.parse(said, java.time.LocalDateTime.now()) { Apps.all(c).map { it.label } }?.let { "Known command" to it } ?: ("Own AI" to understand(c, said))
        val ms = System.currentTimeMillis() - at
        val what = when (hit) {
            is Reflex.Do -> if (hit.tool == "open_app") "would open ${hit.args["name"]}" else "would do: ${hit.tool.replace('_', ' ')}" + hit.args.filterKeys { it in setOf("name", "level", "on", "page", "which") }.values.joinToString("") { " $it" }
            is Reflex.Ask -> "would ask: “${hit.question}”"
            is Reflex.Hint -> "would say: “${hit.text}”"
            null -> return@withContext "Not something it can do without the internet ($ms ms)"
        }
        "$how, $what ($ms ms)"
    }
}
