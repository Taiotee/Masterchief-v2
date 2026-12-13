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
    private var locked: LockedListener? = null

    val isListening: Boolean get() = service != null || locked != null

    /** What the wake word is doing, for the Voice panel ("Listening…", last check, errors). */
    private val _status = MutableStateFlow("Off")
    val status: StateFlow<String> = _status.asStateFlow()
    private val _lastHeard = MutableStateFlow("")
    val lastHeard: StateFlow<String> = _lastHeard.asStateFlow()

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
        onRejected: (Double, Double) -> Unit = { _, _ -> },
    ): Boolean {
        if (isListening) return true
        return try {
            val m = loadModel(context) ?: return false
            var lastFire = 0L
            fun fire(who: Persona) {
                val now = System.currentTimeMillis()
                if (now - lastFire < 2500) return
                lastFire = now
                onWake(who)
            }
            if (lock != null) {
                // With a voice lock: our own listener keeps the audio so the whole phrase can be checked.
                locked = LockedListener(context.applicationContext, m, lock, ::fire, onRejected, onError).also { it.start() }
                activeLockKey = lock.key
                _status.value = "Listening — your voice only"
                return true
            }
            val rec = Recognizer(m, 16000f, GRAMMAR)
            val s = SpeechService(rec, 16000f)
            s.startListening(object : RecognitionListener {
                // Without a voice lock: react on the first partial hit (fastest).
                override fun onPartialResult(hypothesis: String?) {
                    personaIn(hypothesis?.substringAfter(":").orEmpty())?.let(::fire)
                }
                override fun onResult(hypothesis: String?) {}
                override fun onFinalResult(hypothesis: String?) {}
                override fun onError(exception: Exception?) {
                    _status.value = "⚠ " + (exception?.message ?: "Wake word error") + " — retrying"
                    runCatching { s.stop(); s.shutdown() }
                    if (service === s) service = null
                    onError(exception?.message ?: "Wake word error")
                }
                override fun onTimeout() {}
            })
            service = s
            activeLockKey = null
            _status.value = "Listening — any voice"
            true
        } catch (e: Exception) {
            _status.value = "⚠ " + (e.message ?: "Could not start the wake word")
            onError(e.message ?: "Could not start the wake word")
            false
        }
    }

    /**
     * Wake listening with a voice lock: reads the microphone itself, keeps the audio of the current
     * phrase, and when a wake phrase is heard checks that whole clip against the voiceprint.
     */
    private class LockedListener(
        private val context: Context,
        private val model: Model,
        private val lock: VoicePrint.Lock,
        private val onWake: (Persona) -> Unit,
        private val onRejected: (Double, Double) -> Unit,
        private val onError: (String) -> Unit,
    ) {
        @Volatile private var running = true
        private val main = android.os.Handler(android.os.Looper.getMainLooper())
        private val thread = Thread({ loop() }, "wake-locked")

        fun start() = thread.start()

        fun stop() {
            running = false
            runCatching { thread.join(1500) }
        }

        @android.annotation.SuppressLint("MissingPermission")
        private fun loop() {
            val rec = runCatching { Recognizer(model, 16000f, GRAMMAR) }.getOrElse { e -> failed(e.message ?: "Wake word error"); return }
            val minBuf = android.media.AudioRecord.getMinBufferSize(16000, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT)
            val ar = android.media.AudioRecord(
                android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
                android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, 16000)
            )
            val segment = ArrayDeque<ShortArray>()   // audio since the last finished phrase (max 5 s)
            try {
                if (ar.state != android.media.AudioRecord.STATE_INITIALIZED) { failed("Microphone is busy"); return }
                ar.startRecording()
                while (running) {
                    val buf = ShortArray(1600)
                    val n = ar.read(buf, 0, buf.size)
                    if (n <= 0) continue
                    val chunk = if (n == buf.size) buf else buf.copyOf(n)
                    segment.addLast(chunk)
                    while (segment.size > 50) segment.removeFirst()
                    if (rec.acceptWaveForm(chunk, chunk.size)) {
                        val who = personaIn(runCatching { org.json.JSONObject(rec.result).optString("text") }.getOrDefault(""))
                        if (who != null) {
                            val clip = ShortArray(segment.sumOf { it.size })
                            var o = 0
                            segment.forEach { c -> c.copyInto(clip, o); o += c.size }
                            Thread({ verify(clip, who) }, "wake-verify").start()
                        }
                        segment.clear()
                    }
                }
            } catch (e: Exception) {
                failed(e.message ?: "Wake word error")
            } finally {
                runCatching { ar.stop() }
                ar.release()
                rec.close()
            }
        }

        /** The listener stopped by itself: free the slot so it can be restarted, and tell the service. */
        private fun failed(msg: String) {
            main.post {
                if (locked === this) { locked = null; activeLockKey = null }
                _status.value = "⚠ $msg — retrying"
                if (running) onError(msg)
            }
        }

        private fun verify(clip: ShortArray, who: Persona) {
            val speech = VoicePrint.trimSpeech(clip)
            val v = runCatching { VoicePrint.embed(context, speech, speech.size) }.getOrNull()
            val (d, lim) = if (v == null) 1.0 to 0.0 else lock.check(v)
            val ok = v != null && d <= lim
            val pct = ((1 - d) * 100).toInt().coerceIn(0, 100)
            val need = ((1 - lim) * 100).toInt().coerceIn(0, 100)
            val time = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())
            _lastHeard.value = "$time heard “${if (who == Persona.CORTANA) "Cortana" else "Chief"}” — " +
                (if (v == null) "too little speech to check" else "voice match $pct% (needs $need%)") + if (ok) " → answered" else " → ignored"
            main.post { if (running) { if (ok) onWake(who) else onRejected(d, lim) } }
        }
    }

    /** Stops listening and frees the microphone (e.g. while a command is being heard). */
    fun stop() {
        service?.let { runCatching { it.stop(); it.shutdown() } }
        service = null
        locked?.stop()
        locked = null
        _status.value = "Off"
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
