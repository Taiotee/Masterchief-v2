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
     * Cortana is listened for as words it does know that sound the same. Ordinary speech gets decoy words to land on.
     * Tuned on 1,680 test recordings (10 voices, 3 speeds, quiet and noisy): Cortana caught 74%, Chief 92%,
     * false wakes on everyday sentences 5% — before, Cortana was never caught.
     */
    private val CORTANA_ALIASES = listOf("cortana", "cortona", "court tana", "core tana", "quarter tana")
    private val CHIEF_ALIASES = listOf("chief")

    private val GRAMMAR_WORDS = listOf(
        "cortina", "hey cortina", "cortona", "hey cortona", "court tana", "core tana", "core tanya", "court tanya", "quarter tana",
        "chief", "master chief",
        // decoys: everyday words that sound close, so ordinary speech doesn't get forced onto a wake word
        "court", "core", "corporate", "certain", "curtain", "carton", "car", "cortisol", "tanya", "tuna", "anna", "quarter", "corner",
        "check", "chef", "cheap", "chip", "cheese", "she", "sheep", "the", "a",
        "[unk]",
    )

    /** Chief's detector, exactly as it has always been (it worked well): fires on the first partial hit. */
    private const val CHIEF_GRAMMAR = """["cortana", "hey cortana", "chief", "master chief", "[unk]"]"""

    /** Wake phrases plus decoys, as a Vosk grammar. Words missing from the model are ignored by it. */
    val GRAMMAR: String = org.json.JSONArray(GRAMMAR_WORDS).toString()

    /** Alternatives the recogniser reports per phrase; Cortana counts if any of them has her. */
    private const val ALTERNATIVES = 4
    /** Consecutive partial results naming Cortana that count as a wake (fast path, before the phrase ends). */
    private const val PARTIAL_RUN = 3

    private fun has(text: String, aliases: List<String>): Boolean {
        val t = " " + text.lowercase().replace(Regex("[^a-z ]"), " ").replace(Regex("\\s+"), " ").trim() + " "
        return aliases.any { " $it " in t }
    }

    fun personaIn(text: String): Persona? = when {
        has(text, CORTANA_ALIASES) || has(text, listOf("cortina")) -> Persona.CORTANA
        has(text, CHIEF_ALIASES) -> Persona.CHIEF
        else -> null
    }

    /** A finished phrase (with alternatives) → the persona called, and what was heard. */
    private fun personaInResult(json: String): Pair<Persona?, String> {
        val o = runCatching { org.json.JSONObject(json) }.getOrNull() ?: return null to ""
        val alts = o.optJSONArray("alternatives")
        val texts = if (alts != null) (0 until alts.length()).map { alts.getJSONObject(it).optString("text") } else listOf(o.optString("text"))
        val top = texts.firstOrNull().orEmpty()
        texts.take(ALTERNATIVES).firstOrNull { has(it, CORTANA_ALIASES) }?.let { return Persona.CORTANA to it }
        if (has(top, CHIEF_ALIASES)) return Persona.CHIEF to top
        return null to top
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

    /** Whether the running listener is the new one on trial (to restart when the switch changes). */
    @Volatile var activeTrial = false
        private set
    /** The new listener's own measure, in tenths of a second since Spartan started: heard, and put through the full check. */
    @Volatile private var trialHeard = 0L
    @Volatile private var trialChecked = 0L

    /** "The full speech check ran 4% of 2 h 10 min", or null before there's something to tell. */
    fun trialText(): String? {
        val t = trialHeard; if (t < 600) return null
        val min = t / 600
        val p = 100.0 * trialChecked / t
        return "New listener: the full speech check ran ${if (p < 1) "less than 1" else Math.round(p).toString()}% of the last ${if (min < 60) "$min min" else "${min / 60} h ${min % 60} min"} (today's listener runs it all the time)."
    }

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
        trial: Boolean = false,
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
            listener = Listener(context.applicationContext, m, lock, ::fire, onRejected, onError, onSilenced, trial).also { it.start() }
            activeLockKey = lock?.key
            activeTrial = trial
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
        private val trial: Boolean,
    ) {
        @Volatile private var running = true
        private val main = android.os.Handler(android.os.Looper.getMainLooper())
        private val thread = Thread({ if (trial) trialLoop() else loop() }, "wake-listener")

        fun start() = thread.start()

        fun stop() {
            running = false
            runCatching { thread.join(1500) }
        }

        @android.annotation.SuppressLint("MissingPermission")
        private fun loop() {
            // Two small recognisers on the same audio: Cortana's (tuned look-alikes) and Chief's (unchanged).
            val rec = runCatching { Recognizer(model, 16000f, GRAMMAR).apply { setMaxAlternatives(ALTERNATIVES) } }
                .getOrElse { e -> failed(e.message ?: "Wake word error"); return }
            val recChief = runCatching { Recognizer(model, 16000f, CHIEF_GRAMMAR) }
                .getOrElse { e -> rec.close(); failed(e.message ?: "Wake word error"); return }
            val minBuf = android.media.AudioRecord.getMinBufferSize(16000, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT)
            val ar = android.media.AudioRecord(
                android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
                android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, 16000)
            )
            val segment = ArrayDeque<ShortArray>()   // audio since the last finished phrase (max 5 s)
            var silentMs = 0L
            var silenced = false
            var partialRun = 0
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
                    var who: Persona? = null
                    var heard = ""
                    val finished = rec.acceptWaveForm(chunk, chunk.size)
                    if (finished) {
                        val (w, h) = personaInResult(rec.result)
                        if (w == Persona.CORTANA) { who = w; heard = h }
                        partialRun = 0
                        if (w == null && personaIn(h) != null) _lastHeard.value = "${stamp()} heard “$h” → not sure enough, ignored"
                    } else {
                        val partial = runCatching { org.json.JSONObject(rec.partialResult).optString("partial") }.getOrDefault("")
                        partialRun = if (has(partial, CORTANA_ALIASES)) partialRun + 1 else 0
                        if (partialRun >= PARTIAL_RUN) { who = Persona.CORTANA; heard = partial; partialRun = 0; rec.reset() }
                    }
                    // Chief, as before: any voice → first partial hit; voice lock → the finished phrase.
                    if (who == null) {
                        if (recChief.acceptWaveForm(chunk, chunk.size)) {
                            val t = runCatching { org.json.JSONObject(recChief.result).optString("text") }.getOrDefault("")
                            if (lock != null && has(t, CHIEF_ALIASES)) { who = Persona.CHIEF; heard = t }
                        } else if (lock == null) {
                            val t = runCatching { org.json.JSONObject(recChief.partialResult).optString("partial") }.getOrDefault("")
                            if (has(t, CHIEF_ALIASES)) { who = Persona.CHIEF; heard = t; recChief.reset() }
                        }
                    } else recChief.acceptWaveForm(chunk, chunk.size)
                    if (who != null) {
                        if (lock == null) {
                            _lastHeard.value = "${stamp()} heard “$heard” → answered"
                            val p = who
                            main.post { if (running) onWake(p) }
                        } else {
                            val clip = ShortArray(segment.sumOf { it.size })
                            var o = 0
                            segment.forEach { c -> c.copyInto(clip, o); o += c.size }
                            val p = who; val h = heard
                            Thread({ verify(clip, p, h) }, "wake-verify").start()
                        }
                        segment.clear()
                    } else if (finished) segment.clear()   // a phrase ended: start collecting the next one
                }
            } catch (e: Exception) {
                failed(e.message ?: "Wake word error")
            } finally {
                runCatching { ar.stop() }
                ar.release()
                rec.close()
                recChief.close()
                if (silenced) _silenced.value = false
            }
        }

        // ---------------- the new listener, on trial ----------------

        /** Today's full check for [WakeSteps]: the same two recognisers and the same rules as in [loop]. */
        private inner class FullCheck : WakeSteps.Full {
            private val rec = Recognizer(model, 16000f, GRAMMAR).apply { setMaxAlternatives(ALTERNATIVES) }
            private val recChief = runCatching { Recognizer(model, 16000f, CHIEF_GRAMMAR) }.getOrElse { rec.close(); throw it }
            private var partialRun = 0

            override fun fresh() { rec.finalResult; recChief.finalResult; partialRun = 0 }

            override fun feed(chunk: ShortArray): Pair<WakeSteps.Who, String>? {
                var who: Pair<WakeSteps.Who, String>? = null
                if (rec.acceptWaveForm(chunk, chunk.size)) {
                    val (w, h) = personaInResult(rec.result)
                    if (w == Persona.CORTANA) who = WakeSteps.Who.CORTANA to h
                    partialRun = 0
                } else {
                    val partial = runCatching { org.json.JSONObject(rec.partialResult).optString("partial") }.getOrDefault("")
                    partialRun = if (has(partial, CORTANA_ALIASES)) partialRun + 1 else 0
                    if (partialRun >= PARTIAL_RUN) { who = WakeSteps.Who.CORTANA to partial; partialRun = 0; rec.reset() }
                }
                if (who == null) {
                    if (recChief.acceptWaveForm(chunk, chunk.size)) recChief.result
                    else {
                        val t = runCatching { org.json.JSONObject(recChief.partialResult).optString("partial") }.getOrDefault("")
                        if (has(t, CHIEF_ALIASES)) { who = WakeSteps.Who.CHIEF to t; recChief.reset() }
                    }
                } else recChief.acceptWaveForm(chunk, chunk.size)
                return who
            }

            fun close() { rec.close(); recChief.close() }
        }

        @android.annotation.SuppressLint("MissingPermission")
        private fun trialLoop() {
            // if the new one can't start for any reason, today's listener takes over
            val ear = runCatching { TinyEar(context.assets.open("wake.bin").use { it.readBytes() }) }.getOrNull() ?: return loop()
            val full = runCatching { FullCheck() }.getOrElse { e -> failed(e.message ?: "Wake word error"); return }
            val steps = WakeSteps(ear, full, lock != null)
            val minBuf = android.media.AudioRecord.getMinBufferSize(16000, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT)
            val ar = android.media.AudioRecord(
                android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
                android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, 32000)
            )
            var silentMs = 0L
            var silenced = false
            var told = 0L; var toldChecked = 0L
            fun status() { _status.value = if (lock != null) "New listener — your voice only" else "New listener — any voice" }
            try {
                if (ar.state != android.media.AudioRecord.STATE_INITIALIZED) { failed("Microphone is busy"); return }
                ar.startRecording()
                main.post { if (running && listener === this) status() }
                while (running) {
                    val buf = ShortArray(1600)
                    val n = ar.read(buf, 0, buf.size)
                    if (n <= 0) continue
                    val chunk = if (n == buf.size) buf else buf.copyOf(n)

                    // Android hands a blocked microphone over as pure digital silence.
                    if (chunk.all { it in -2..2 }) silentMs += n / 16 else silentMs = 0
                    if (!silenced && silentMs >= 15_000) {
                        silenced = true; _silenced.value = true
                        _status.value = "⚠ Microphone blocked — open Spartan OS to re-arm"
                        main.post { onSilenced(true) }
                    } else if (silenced && silentMs == 0L) {
                        silenced = false; _silenced.value = false
                        status()
                        main.post { onSilenced(false) }
                    }

                    val hit = steps.feed(chunk)
                    if (hit != null || steps.total - told >= 100) {
                        trialHeard += steps.total - told; trialChecked += steps.checked - toldChecked
                        told = steps.total; toldChecked = steps.checked
                    }
                    if (hit == null) continue
                    val p = if (hit.who == WakeSteps.Who.CORTANA) Persona.CORTANA else Persona.CHIEF
                    val clip = hit.clip
                    if (clip == null) {
                        _lastHeard.value = "${stamp()} heard “${hit.why}” → answered"
                        main.post { if (running) onWake(p) }
                    } else Thread({ verify(clip, p, hit.why) }, "wake-verify").start()
                }
            } catch (e: Exception) {
                failed(e.message ?: "Wake word error")
            } finally {
                runCatching { ar.stop() }
                ar.release()
                full.close()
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
            val media = runCatching { context.getSystemService(android.media.AudioManager::class.java).isMusicActive }.getOrDefault(false)
            val (d, lim) = if (v == null) 1.0 to 0.0 else l.check(v, media)
            val ok = v != null && d <= lim
            if (ok) { VoicePrint.lastWake = v; VoicePrint.lastWakeAt = System.currentTimeMillis() }
            val pct = ((1 - d) * 100).toInt().coerceIn(0, 100)
            val need = ((1 - lim) * 100).toInt().coerceIn(0, 100)
            _lastHeard.value = "${stamp()} heard “$heard” — " +
                (if (v == null) "too little speech to check" else "voice match $pct% (needs $need%)") +
                (if (media) " · phone playing sound: strict" else "") + if (ok) " → answered" else " → ignored"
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
