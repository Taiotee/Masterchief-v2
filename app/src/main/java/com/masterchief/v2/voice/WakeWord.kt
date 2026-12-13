package com.masterchief.v2.voice

import android.content.Context
import com.masterchief.v2.conversation.Persona
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/**
 * Offline wake word ("Cortana" / "Chief") using the Vosk speech engine with a tiny
 * restricted grammar, so it runs entirely on the phone and costs no AI credit.
 * The ~40 MB English model is downloaded once from alphacephei.com.
 */
object WakeWord {

    private const val MODEL_NAME = "vosk-model-small-en-us-0.15"
    private const val MODEL_URL = "https://alphacephei.com/vosk/models/$MODEL_NAME.zip"

    sealed interface ModelState {
        data object Missing : ModelState
        data class Downloading(val progress: Float) : ModelState
        data object Ready : ModelState
        data class Failed(val reason: String) : ModelState
    }

    private val _state = MutableStateFlow<ModelState>(ModelState.Missing)
    val state: StateFlow<ModelState> = _state.asStateFlow()

    private fun root(context: Context) = File(context.filesDir, "vosk")
    private fun modelDir(context: Context) = File(root(context), MODEL_NAME)

    fun refresh(context: Context) {
        if (_state.value is ModelState.Downloading) return
        _state.value = if (File(modelDir(context), "am").exists()) ModelState.Ready else ModelState.Missing
    }

    /** Downloads and unpacks the wake-word model (~40 MB). */
    suspend fun download(context: Context) = withContext(Dispatchers.IO) {
        if (_state.value is ModelState.Downloading) return@withContext
        _state.value = ModelState.Downloading(0f)
        val tmp = File(context.cacheDir, "$MODEL_NAME.zip")
        try {
            val client = OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build()
            client.newCall(Request.Builder().url(MODEL_URL).build()).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("Download failed (${resp.code})")
                val body = resp.body ?: throw IllegalStateException("Empty download")
                val total = body.contentLength().takeIf { it > 0 } ?: 41_000_000L
                tmp.outputStream().use { out ->
                    val input = body.byteStream()
                    val buf = ByteArray(64 * 1024)
                    var read = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        read += n
                        _state.value = ModelState.Downloading((read.toFloat() / total).coerceIn(0f, 0.99f))
                    }
                }
            }
            val dest = root(context)
            dest.deleteRecursively()
            dest.mkdirs()
            ZipInputStream(tmp.inputStream().buffered()).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    val f = File(dest, e.name)
                    if (!f.canonicalPath.startsWith(dest.canonicalPath)) continue // zip-slip guard
                    if (e.isDirectory) f.mkdirs() else {
                        f.parentFile?.mkdirs()
                        f.outputStream().use { zip.copyTo(it) }
                    }
                }
            }
            _state.value = if (File(modelDir(context), "am").exists()) ModelState.Ready
            else ModelState.Failed("Model files missing after unpacking")
        } catch (e: Exception) {
            _state.value = ModelState.Failed(e.message ?: "Download failed")
        } finally {
            tmp.delete()
        }
    }

    // ---------------- listening ----------------

    private var model: Model? = null
    private var service: SpeechService? = null

    val isListening: Boolean get() = service != null

    /**
     * Starts continuous low-power listening. Calls [onWake] on the main thread with the
     * persona that was called. Returns false if the model is missing or the mic is busy.
     */
    fun start(context: Context, onWake: (Persona) -> Unit, onError: (String) -> Unit): Boolean {
        if (service != null) return true
        if (!File(modelDir(context), "am").exists()) return false
        return try {
            LibVosk.setLogLevel(LogLevel.WARNINGS)
            val m = model ?: Model(modelDir(context).absolutePath).also { model = it }
            val grammar = """["cortana", "hey cortana", "chief", "master chief", "[unk]"]"""
            val rec = Recognizer(m, 16000f, grammar)
            val s = SpeechService(rec, 16000f)
            var lastFire = 0L
            s.startListening(object : RecognitionListener {
                private fun check(json: String?) {
                    val text = json?.substringAfter(":")?.lowercase().orEmpty()
                    val who = when {
                        "cortana" in text -> Persona.CORTANA
                        "chief" in text -> Persona.CHIEF
                        else -> null
                    } ?: return
                    val now = System.currentTimeMillis()
                    if (now - lastFire < 2500) return
                    lastFire = now
                    onWake(who)
                }
                override fun onPartialResult(hypothesis: String?) = check(hypothesis)
                override fun onResult(hypothesis: String?) {}
                override fun onFinalResult(hypothesis: String?) {}
                override fun onError(exception: Exception?) { onError(exception?.message ?: "Wake word error") }
                override fun onTimeout() {}
            })
            service = s
            true
        } catch (e: Exception) {
            onError(e.message ?: "Could not start the wake word")
            false
        }
    }

    /** Stops listening and frees the microphone (e.g. while a command is being heard). */
    fun stop() {
        service?.let { runCatching { it.stop(); it.shutdown() } }
        service = null
    }

    /** Set by the presence service: restarts wake listening when it should be running. */
    @Volatile var resumer: (() -> Unit)? = null

    /**
     * Runs [block] with the microphone free (and without Cortana's own voice triggering
     * the wake word), then resumes wake listening if it was on.
     */
    suspend fun <T> pausedWhile(block: suspend () -> T): T {
        val was = withContext(Dispatchers.Main) { isListening.also { stop() } }
        try {
            return block()
        } finally {
            if (was) withContext(Dispatchers.Main) { resumer?.invoke() }
        }
    }
}
