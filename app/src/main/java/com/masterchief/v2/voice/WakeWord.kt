package com.masterchief.v2.voice

import android.content.Context
import com.masterchief.v2.conversation.Persona
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import java.io.File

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

    private fun modelDir(context: Context) = ModelFiles.dir(context, MODEL_NAME)

    fun refresh(context: Context) {
        if (_state.value is ModelState.Downloading) return
        _state.value = if (File(modelDir(context), "am").exists()) ModelState.Ready else ModelState.Missing
    }

    /** Downloads and unpacks the wake-word model (~40 MB). */
    suspend fun download(context: Context) {
        if (_state.value is ModelState.Downloading) return
        _state.value = ModelState.Downloading(0f)
        _state.value = try {
            ModelFiles.fetch(context, MODEL_URL, MODEL_NAME, 41_000_000L) { _state.value = ModelState.Downloading(it) }
            if (File(modelDir(context), "am").exists()) ModelState.Ready else ModelState.Failed("Model files missing after unpacking")
        } catch (e: Exception) {
            ModelState.Failed(e.message ?: "Download failed")
        }
    }

    // ---------------- listening ----------------

    private var model: Model? = null
    private var service: SpeechService? = null

    val isListening: Boolean get() = service != null

    /** The voice lock the current listener was started with (to restart when it changes). */
    @Volatile var activeLockKey: String? = null
        private set

    const val GRAMMAR = """["cortana", "hey cortana", "chief", "master chief", "[unk]"]"""

    fun personaIn(text: String): Persona? {
        val t = text.lowercase()
        return when {
            "cortana" in t -> Persona.CORTANA
            "chief" in t -> Persona.CHIEF
            else -> null
        }
    }

    /** The speech model, loaded once (null if not installed). */
    @Synchronized
    fun loadModel(context: Context): Model? {
        if (!File(modelDir(context), "am").exists()) return null
        LibVosk.setLogLevel(LogLevel.WARNINGS)
        return model ?: Model(modelDir(context).absolutePath).also { model = it }
    }

    /**
     * Starts continuous low-power listening. Calls [onWake] on the main thread with the
     * persona that was called. Returns false if the model is missing or the mic is busy.
     */
    fun start(
        context: Context,
        onWake: (Persona) -> Unit,
        onError: (String) -> Unit,
        lock: VoicePrint.Lock? = null,
        onRejected: (Double) -> Unit = {},
    ): Boolean {
        if (service != null) return true
        return try {
            val m = loadModel(context) ?: return false
            val rec = Recognizer(m, 16000f, GRAMMAR)
            if (lock != null) rec.setSpeakerModel(lock.model)
            val s = SpeechService(rec, 16000f)
            var lastFire = 0L
            fun fire(who: Persona) {
                val now = System.currentTimeMillis()
                if (now - lastFire < 2500) return
                lastFire = now
                onWake(who)
            }
            s.startListening(object : RecognitionListener {
                // Without a voice lock: react on the first partial hit (fastest).
                override fun onPartialResult(hypothesis: String?) {
                    if (lock != null) return
                    personaIn(hypothesis?.substringAfter(":").orEmpty())?.let(::fire)
                }
                // With a voice lock: wait for the phrase to finish, then check whose voice it was.
                override fun onResult(hypothesis: String?) {
                    if (lock == null || hypothesis == null) return
                    val r = runCatching { org.json.JSONObject(hypothesis) }.getOrNull() ?: return
                    val who = personaIn(r.optString("text")) ?: return
                    val dist = VoicePrint.vectorOf(r)?.let(lock::distance)
                    if (dist != null && dist <= lock.limit) fire(who) else onRejected(dist ?: 1.0)
                }
                override fun onFinalResult(hypothesis: String?) {}
                override fun onError(exception: Exception?) { onError(exception?.message ?: "Wake word error") }
                override fun onTimeout() {}
            })
            service = s
            activeLockKey = lock?.key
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
