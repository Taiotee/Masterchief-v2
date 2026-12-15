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

    /*
     * The small offline English model does not know the word "Cortana" (it silently drops it from a grammar), so
     * Cortana is listened for as words it does know that sound the same. Ordinary speech is given decoy words to
     * land on, and a wake only counts when the engine is confident about the whole word.
     */
    private val CORTANA_ALIASES = listOf("cortana", "cortina", "cortona", "court tana", "core tana")
    private val CHIEF_ALIASES = listOf("chief")
    private const val MIN_CONF = 0.6

    private val DECOYS = ("the a to and of is it you i that what in on for my me do can be this have are with call check chef weather " +
        "corner court core corporate certain curtain carton car cart cortisol tanya tony tuna anna donna tottenham quarter correct cord " +
        "cold coat corn tan ten done tunnel cotton turn phone time today good morning hello hey okay please thanks open close set play " +
        "stop start text send message where when how why who tell show chip cheap cheese she sheep teeth beef leaf keep need mister " +
        "master cast caster plaster").split(' ')

    /** Wake phrases plus decoys, as a Vosk grammar. Words missing from the model are ignored by it. */
    val GRAMMAR: String = org.json.JSONArray(
        CORTANA_ALIASES + CORTANA_ALIASES.map { "hey $it" } + listOf("chief", "master chief") + DECOYS + "[unk]"
    ).toString()

    fun personaIn(text: String): Persona? {
        val t = " " + text.lowercase().replace(Regex("[^a-z ]"), " ").replace(Regex("\\s+"), " ") + " "
        return when {
            CORTANA_ALIASES.any { " $it " in t } -> Persona.CORTANA
            CHIEF_ALIASES.any { " $it " in t } -> Persona.CHIEF
            else -> null
        }
    }

    /** A Vosk result with word confidences → the persona called, if the engine was sure enough. */
    private fun personaInResult(json: String, minConf: Double): Pair<Persona?, String> {
        val o = runCatching { org.json.JSONObject(json) }.getOrNull() ?: return null to ""
        val arr = o.optJSONArray("result") ?: return null to o.optString("text")
        val words = (0 until arr.length()).map { arr.getJSONObject(it).let { w -> w.optString("word") to w.optDouble("conf", 0.0) } }
        val text = words.joinToString(" ") { it.first }
        fun find(aliases: List<String>): Double? {
            var best: Double? = null
            for (a in aliases) {
                val parts = a.split(' ')
                for (i in 0..words.size - parts.size) {
                    if ((parts.indices).all { words[i + it].first == parts[it] }) {
                        val c = parts.indices.minOf { words[i + it].second }
                        if (best == null || c > best) best = c
                    }
                }
            }
            return best
        }
        val c = find(CORTANA_ALIASES); val m = find(CHIEF_ALIASES)
        val who = when {
            c != null && c >= minConf && (m == null || c >= m) -> Persona.CORTANA
            m != null && m >= minConf -> Persona.CHIEF
            else -> null
        }
        val conf = listOfNotNull(c, m).maxOrNull()
        return who to (if (conf != null) "$text (${(conf * 100).toInt()}% sure)" else text)
    }

    /** The speech model, loaded once (null if not installed). */
    @Synchronized
    fun loadModel(context: Context): Model? {
        if (!File(modelDir(context), "am").exists()) return null
        LibVosk.setLogLevel(LogLevel.WARNINGS)
        return model ?: Model(modelDir(context).absolutePath).also { model = it }
    }

    private var model: Model? = null
    private var listener: Listener? = null

    val isListening: Boolean get() = listener != null

    /** What the wake word is doing, for the Voice panel ("Listening…", last check, errors). */
    private val _status = MutableStateFlow("Off")
    val status: StateFlow<String> = _status.asStateFlow()
    private val _lastHeard = MutableStateFlow("")
    val lastHeard: StateFlow<String> = _lastHeard.asStateFlow()

    /** True when Android is giving the listener silence (e.g. restarted in the background, or the mic privacy toggle). */
    private val _silenced = MutableStateFlow(false)
    val silenced: StateFlow<Boolean> = _silenced.asStateFlow()

    /** The voice lock the current listener was started with (to restart when it changes). */
    @Volatile var activeLockKey: String? = null
        private set

    private fun stamp() = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())

    /**
     * Starts continuous low-power listening. Calls [onWake] on the main thread with the persona that was
     * called. [onSilenced] fires when the microphone delivers only silence (Android blocked it).
     */
    fun start(
        context: Context,
        onWake: (Persona) -> Unit,
        onError: (String) -> Unit,
        lock: VoicePrint.Lock? = null,
        onRejected: (Double, Double) -> Unit = { _, _ -> },
        onSilenced: (Boolean) -> Unit = {},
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
            listener = Listener(context.applicationContext, m, lock, ::fire, onRejected, onError, onSilenced).also { it.start() }
            activeLockKey = lock?.key
            _status.value = if (lock != null) "Listening — your voice only" else "Listening — any voice"
            true
        } catch (e: Exception) {
            _status.value = "⚠ " + (e.message ?: "Could not start the wake word")
            onError(e.message ?: "Could not start the wake word")
            false
        }
    }

    /**
     * Reads the microphone itself: feeds the recogniser, keeps the audio of the current phrase (for the voice lock),
     * and notices when Android silences the microphone.
     */
    private class Listener(
        private val context: Context,
        private val model: Model,
        private val lock: VoicePrint.Lock?,
        private val onWake: (Persona) -> Unit,
        private val onRejected: (Double, Double) -> Unit,
        private val onError: (String) -> Unit,
        private val onSilenced: (Boolean) -> Unit,
    ) {
        @Volatile private var running = true
        private val main = android.os.Handler(android.os.Looper.getMainLooper())
        private val thread = Thread({ loop() }, "wake-listener")

        fun start() = thread.start()

        fun stop() {
            running = false
            runCatching { thread.join(1500) }
        }

        @android.annotation.SuppressLint("MissingPermission")
        private fun loop() {
            val rec = runCatching { Recognizer(model, 16000f, GRAMMAR).apply { setWords(true) } }
                .getOrElse { e -> failed(e.message ?: "Wake word error"); return }
            val minBuf = android.media.AudioRecord.getMinBufferSize(16000, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT)
            val ar = android.media.AudioRecord(
                android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
                android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, 16000)
            )
            val segment = ArrayDeque<ShortArray>()   // audio since the last finished phrase (max 5 s)
            var silentMs = 0L
            var silenced = false
            try {
                if (ar.state != android.media.AudioRecord.STATE_INITIALIZED) { failed("Microphone is busy"); return }
                ar.startRecording()
                while (running) {
                    val buf = ShortArray(1600)
                    val n = ar.read(buf, 0, buf.size)
                    if (n <= 0) continue
                    val chunk = if (n == buf.size) buf else buf.copyOf(n)

                    // Android hands a blocked microphone over as pure digital silence.
                    var peak = 0
                    for (v in chunk) { val a = if (v < 0) -v else v.toInt(); if (a > peak) peak = a }
                    if (peak <= 2) silentMs += n / 16 else silentMs = 0
                    if (!silenced && silentMs >= 15_000) {
                        silenced = true; _silenced.value = true
                        _status.value = "⚠ Microphone blocked — open Spartan OS to re-arm"
                        main.post { onSilenced(true) }
                    } else if (silenced && silentMs == 0L) {
                        silenced = false; _silenced.value = false
                        _status.value = if (lock != null) "Listening — your voice only" else "Listening — any voice"
                        main.post { onSilenced(false) }
                    }

                    segment.addLast(chunk)
                    while (segment.size > 50) segment.removeFirst()
                    if (rec.acceptWaveForm(chunk, chunk.size)) {
                        val (who, heard) = personaInResult(rec.result, MIN_CONF)
                        if (heard.isNotBlank() && (personaIn(heard) != null)) {
                            if (who == null) _lastHeard.value = "${stamp()} heard “$heard” → not sure enough, ignored"
                        }
                        if (who != null) {
                            if (lock == null) {
                                _lastHeard.value = "${stamp()} heard “$heard” → answered"
                                main.post { if (running) onWake(who) }
                            } else {
                                val clip = ShortArray(segment.sumOf { it.size })
                                var o = 0
                                segment.forEach { c -> c.copyInto(clip, o); o += c.size }
                                Thread({ verify(clip, who, heard) }, "wake-verify").start()
                            }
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
                if (silenced) _silenced.value = false
            }
        }

        /** The listener stopped by itself: free the slot so it can be restarted, and tell the service. */
        private fun failed(msg: String) {
            main.post {
                if (listener === this) { listener = null; activeLockKey = null }
                _status.value = "⚠ $msg — retrying"
                if (running) onError(msg)
            }
        }

        private fun verify(clip: ShortArray, who: Persona, heard: String) {
            val l = lock ?: return
            val speech = VoicePrint.trimSpeech(clip)
            val v = runCatching { VoicePrint.embed(context, speech, speech.size) }.getOrNull()
            val (d, lim) = if (v == null) 1.0 to 0.0 else l.check(v)
            val ok = v != null && d <= lim
            val pct = ((1 - d) * 100).toInt().coerceIn(0, 100)
            val need = ((1 - lim) * 100).toInt().coerceIn(0, 100)
            _lastHeard.value = "${stamp()} heard “$heard” — " +
                (if (v == null) "too little speech to check" else "voice match $pct% (needs $need%)") + if (ok) " → answered" else " → ignored"
            main.post { if (running) { if (ok) onWake(who) else onRejected(d, lim) } }
        }
    }

    /** Stops listening and frees the microphone (e.g. while a command is being heard). */
    fun stop() {
        listener?.stop()
        listener = null
        _silenced.value = false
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
