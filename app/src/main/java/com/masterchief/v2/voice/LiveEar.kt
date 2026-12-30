package com.masterchief.v2.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.os.Build
import androidx.core.content.ContextCompat
import com.masterchief.v2.conversation.Persona
import com.masterchief.v2.data.VoiceSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.vosk.Recognizer
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Natural voice conversation on one microphone that stays open for the whole exchange — the way a person
 * listens. While Cortana or Chief speaks, the mic keeps listening (with the phone's echo cancelling): talk over
 * them and they stop at once, and what you said is kept from the first syllable. When they finish, there's no
 * gap before listening — anything you say straight away is caught. The end of your turn is a natural pause
 * (longer if you trail off on "and…", "but…"). Away from her voice it uses the phone's plain speech mic (no
 * processing that blurs words). The recording goes to the phone's own recogniser where it accepts one (Android 13+),
 * with Gemini (the user's key) as the backup.
 */
object LiveEar {

    private const val RATE = 16000
    private const val FRAME = 640              // 40 ms
    private const val FRAME_MS = 40
    private const val MIN_THR = 0.0035f        // ≈ −49 dBFS: soft speech still counts
    private const val MAX_FRAMES = 3 * 60 * 1000 / FRAME_MS

    /** What the user said: the audio from its very start, the offline engine's rough guess, and whether they cut in. */
    class Captured(val audio: ShortArray, val rough: String, val interrupted: Boolean, val sure: Boolean = true)

    @Volatile private var tap = false

    /** Tapping the mic while she talks: stop her and listen, as if the user had spoken over her. */
    fun interrupt() { tap = true }

    private val CUT_WORDS = setOf(
        "stop", "wait", "no", "nope", "hold", "actually", "cortana", "chief", "sorry", "hang", "enough", "quiet", "pause", "shut", "okay", "ok", "hey",
    )
    private val ECHO_JUNK = setOf("the", "a", "an", "uh", "um", "huh", "ah", "oh", "eh", "hmm", "mm", "is", "it", "in", "of", "to", "and")
    private val TRAILING = setOf("and", "but", "so", "or", "um", "uh", "the", "a", "an", "to", "of", "because", "like", "i", "my", "for", "with", "then", "if", "that", "is")

    private fun words(t: String) = Regex("[a-z']+").findAll(t.lowercase()).map { it.value }.filter { it != "unk" }.toList()

    /** Natural conversation can run: it's switched on, the mic is allowed, and something can write speech down. */
    suspend fun usable(context: Context, settings: VoiceSettings): Boolean {
        if (Build.VERSION.SDK_INT >= 33 && pipeState(context) == 1 && settings.naturalListening &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
            runCatching { WakeWord.loadModel(context) }.getOrNull() != null) return true
        if (!settings.naturalListening) return false
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false
        if (runCatching { WakeWord.loadModel(context) }.getOrNull() == null) return false
        val gemini = runCatching { com.masterchief.v2.SpartanApp.instance.settings.current().geminiKey.isNotBlank() }.getOrDefault(false)
        return gemini || com.masterchief.v2.local.Offline.noInternet(context) || (Build.VERSION.SDK_INT >= 33 && pipeState(context) >= 0)
    }

    // ---------------------------------------------------------------- the two moves of a conversation

    /** Listens for one request (nothing is being spoken). [VoiceIn.Result.Nothing] if the user stays quiet for [waitMs]. */
    suspend fun listen(
        context: Context,
        waitMs: Long,
        ignoreMs: Long,
        lastReply: String,
        onPartial: (String) -> Unit,
        onProcessing: (String) -> Unit = {},
    ): VoiceIn.Result {
        val cap: Captured? = try {
            capture(context, null, {}, "", true, waitMs, ignoreMs, {}, onPartial)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // mic couldn't open this way: the phone's recogniser, which gives no sound to check the voice in
            val r = VoiceIn.listen(context, onPartial = onPartial)
            return if (r is VoiceIn.Result.Heard && VoiceId.check(context) != null) r.copy(sure = false) else r
        }
        if (cap == null) return VoiceIn.Result.Nothing
        onProcessing(cap.rough)
        val text = transcribe(context, cap, lastReply)
        return if (text.isBlank()) VoiceIn.Result.Nothing else VoiceIn.Result.Heard(text, cap.sure)
    }

    /**
     * Speaks [reply] with the mic open. Returns what the user said next — over the top of her, or straight after —
     * and whether they cut in. [VoiceIn.Result.Nothing] if she finished and they stayed quiet for [waitMs].
     */
    suspend fun speakThenListen(
        context: Context,
        voice: VoiceOut,
        persona: Persona,
        reply: String,
        settings: VoiceSettings,
        waitMs: Long,
        onListening: () -> Unit,
        onPartial: (String) -> Unit,
        onProcessing: (String) -> Unit = {},
        sure: Boolean = true,
    ): Pair<VoiceIn.Result, Boolean> = coroutineScope {
        val speaking = launch { Loud.answering(context, sure) { voice.speak(persona, reply, settings) } }
        val cap = try {
            capture(context, speaking, { voice.stop() }, reply, settings.bargeIn, waitMs, 0, onListening, onPartial)
        } catch (e: CancellationException) {
            voice.stop()
            throw e
        } catch (e: Exception) {
            speaking.join()   // no mic: just finish speaking
            return@coroutineScope VoiceIn.Result.Nothing to false
        }
        if (speaking.isActive) { voice.stop(); speaking.join() }
        if (cap == null) return@coroutineScope VoiceIn.Result.Nothing to false
        onProcessing(cap.rough)
        val text = transcribe(context, cap, reply)
        (if (text.isBlank()) VoiceIn.Result.Nothing else VoiceIn.Result.Heard(text, cap.sure)) to cap.interrupted
    }

    // ---------------------------------------------------------------- the open microphone

    private enum class Phase { SPEAK, WAIT, UTTER }

    private class Shorts {
        var a = ShortArray(RATE * 8); var size = 0
        fun add(b: ShortArray, n: Int) {
            if (size + n > a.size) a = a.copyOf(maxOf(a.size * 2, size + n))
            System.arraycopy(b, 0, a, size, n); size += n
        }
    }

    private class Floats {
        var a = FloatArray(512); var size = 0
        fun add(v: Float) { if (size == a.size) a = a.copyOf(a.size * 2); a[size++] = v }
        operator fun get(i: Int) = a[i]
    }

    private fun rms(b: ShortArray, n: Int): Float {
        var s = 0.0
        for (i in 0 until n) { val v = b[i] / 32768.0; s += v * v }
        return sqrt(s / n.coerceAtLeast(1)).toFloat()
    }

    /** Where the speech that is going on at frame [t] began: back through it until a clear pause, plus a little lead-in. */
    private fun onsetOf(levels: Floats, t: Int, thr: Float, floor: Int): Int {
        var i = t
        var start = t
        var quiet = 0
        while (i > floor && t - i < 2500 / FRAME_MS) {
            i--
            if (levels[i] > thr) { start = i; quiet = 0 } else if (++quiet > 8) break
        }
        return maxOf(floor, start - 5)
    }

    @SuppressLint("MissingPermission")
    private suspend fun capture(
        context: Context,
        speaking: Job?,
        stop: () -> Unit,
        reply: String,
        allowBargeIn: Boolean,
        waitMs: Long,
        ignoreMs: Long,
        onListening: () -> Unit,
        onPartial: (String) -> Unit,
    ): Captured? = withContext(Dispatchers.IO) {
        val model = WakeWord.loadModel(context) ?: throw IllegalStateException("speech engine not ready")
        tap = false
        val check = VoiceId.check(context)
        if (check != null) launch { check.warm() }
        var mine = false                 // the user was recognised in what is being said
        var strikes = 0
        var checkAt = 0
        var lastMine = 0
        var cutChecked = -100
        val startSpeaking = speaking?.isActive == true
        // what was already said while the earbuds were connecting comes first
        val lead = if (startSpeaking) null else MicRoute.takeLead()
        var leadAt = 0
        val leadFrames = (lead?.size ?: 0) / FRAME
        var mic = Mic.open(context, echoCancel = startSpeaking)
        val rec = Recognizer(model, RATE.toFloat())
        val replyWords = words(VoiceOut.cleanForSpeech(reply)).toSet()
        val audio = Shorts()
        val levels = Floats()
        val buf = ShortArray(FRAME)
        val g = ShortArray(FRAME)
        var phase = if (startSpeaking) Phase.SPEAK else Phase.WAIT
        var limit = 0
        var waitFrom = 0
        var onset = -1
        var lastVoiced = 0
        var voicedFrames = 0
        var voicedRun = 0
        var loudRun = 0
        var interrupted = false
        var noise = 0.002f
        var echo = 0f
        val finals = StringBuilder()
        var partial = ""
        var shown = ""
        var quiet = false

        fun ui(block: () -> Unit) { launch(Dispatchers.Main) { runCatching(block) } }
        fun louder(src: ShortArray, from: Int, n: Int, dst: ShortArray) {
            for (i in 0 until n) dst[i] = (src[from + i] * 2).coerceIn(-32768, 32767).toShort()
        }
        fun startUtterance(from: Int, now: Int) {
            onset = from
            phase = Phase.UTTER
            lastVoiced = now
            voicedFrames = 0
            mine = false; strikes = 0; checkAt = 1600 / FRAME_MS
            finals.setLength(0); partial = ""
            rec.reset()
            // let the offline engine hear the user's words from their start (for the live caption and as a fallback)
            var p = from * FRAME
            val tmp = ShortArray(FRAME)
            while (p < audio.size) {
                val n = minOf(FRAME, audio.size - p)
                louder(audio.a, p, n, tmp)
                if (rec.acceptWaveForm(tmp, n)) runCatching { JSONObject(rec.result).optString("text") }.getOrNull()?.let { finals.append(' ').append(it) }
                p += n
            }
            partial = runCatching { JSONObject(rec.partialResult).optString("partial") }.getOrDefault("")
            ui(onListening)
        }
        fun sound(from: Int, to: Int) = audio.a.copyOfRange((from * FRAME).coerceIn(0, audio.size), (to * FRAME).coerceIn(0, audio.size))
        /** Somebody else was talking: forget it and go on waiting for the user. False when the time for that is up. */
        fun ignore(t: Int): Boolean {
            phase = Phase.WAIT; onset = -1; voicedRun = 0; limit = t + 1; interrupted = false
            rec.reset(); finals.setLength(0); partial = ""; shown = ""
            ui { onPartial(VoiceId.IGNORED) }
            return (t - waitFrom).toLong() * FRAME_MS <= waitMs
        }

        try {
            while (isActive) {
                val n = if (lead != null && leadAt + FRAME <= lead.size) { lead.copyInto(buf, 0, leadAt, leadAt + FRAME); leadAt += FRAME; FRAME } else mic.ar.read(buf, 0, FRAME)
                if (n < 0) break
                if (n == 0) continue
                audio.add(buf, n)
                val level = rms(buf, n)
                levels.add(level)
                val t = levels.size - 1
                if (t >= MAX_FRAMES) break
                louder(buf, 0, n, g)
                val fin = rec.acceptWaveForm(g, n)
                val text = runCatching {
                    if (fin) JSONObject(rec.result).optString("text") else JSONObject(rec.partialResult).optString("partial")
                }.getOrDefault("")
                val thr = maxOf(MIN_THR, noise * 3f)

                when (phase) {
                    Phase.SPEAK -> {
                        val fresh = words(text).filter { it !in replyWords }
                        val meaningful = fresh.filter { it !in ECHO_JUNK }
                        if (fresh.isEmpty()) echo = if (echo == 0f) level else echo * 0.9f + level * 0.1f
                        loudRun = if (level > maxOf(thr, echo * 2.5f)) loudRun + 1 else 0
                        val settled = t * FRAME_MS >= 300
                        var cut = tap || (allowBargeIn && settled &&
                            (fresh.any { it in CUT_WORDS } || meaningful.size >= 2 || (meaningful.isNotEmpty() && loudRun >= 8)))
                        val finished = speaking?.isActive != true
                        // another voice doesn't stop her, unless it says "stop"; if her own voice blurs it, the user counts
                        if (cut && !tap && check != null && fresh.none { it in CUT_WORDS }) {
                            if (t - cutChecked < 400 / FRAME_MS) cut = false
                            else { cutChecked = t; if (check.score(sound(t - 1500 / FRAME_MS, t + 1))?.let { VoiceRules.left(it) } == true) cut = false }
                        }
                        when {
                            cut -> {
                                stop()                       // she stops mid-word, like a person would
                                interrupted = true
                                // from where the user's voice began — but never far back into her own words
                                startUtterance(if (tap) t else onsetOf(levels, t, maxOf(thr, echo * 2.5f), maxOf(0, t - 800 / FRAME_MS)), t)
                            }
                            finished && meaningful.isNotEmpty() -> startUtterance(onsetOf(levels, t, maxOf(thr, echo * 2.5f), maxOf(0, t - 800 / FRAME_MS)), t)
                            finished -> {
                                // she's done: switch to the phone's plain speech mic (clearest for recognition) at once
                                runCatching { mic.close() }
                                mic = Mic.open(context, echoCancel = false)
                                phase = Phase.WAIT
                                limit = levels.size; waitFrom = levels.size
                                rec.reset(); voicedRun = 0
                                ui(onListening)
                            }
                        }
                    }
                    Phase.WAIT -> {
                        noise = if (level < thr) noise * 0.95f + level * 0.05f else noise * 0.998f + level * 0.002f
                        if (lead == null && t * FRAME_MS < ignoreMs) continue
                        voicedRun = if (level > thr) voicedRun + 1 else 0
                        if (voicedRun >= 3 || words(text).isNotEmpty()) {
                            startUtterance(onsetOf(levels, t, thr, limit), t)
                        } else if ((t - waitFrom).toLong() * FRAME_MS > waitMs) {
                            quiet = true
                            break
                        }
                    }
                    Phase.UTTER -> {
                        if (fin) {
                            if (text.isNotBlank()) { finals.append(' ').append(text); lastVoiced = t }
                            partial = ""
                        } else if (text != partial) {
                            if (words(text).size > words(partial).size) lastVoiced = t
                            partial = text
                        }
                        if (level > thr) { lastVoiced = t; voicedFrames++ }
                        val so = (finals.toString() + " " + partial).trim()
                        if (so != shown) { shown = so; ui { onPartial(so) } }
                        if (check != null && voicedFrames >= checkAt) {
                            checkAt = voicedFrames + 1200 / FRAME_MS
                            val s = check.score(sound(t - 2000 / FRAME_MS, t + 1), t - 2000 / FRAME_MS < leadFrames)
                            when {
                                s == null -> Unit
                                check.judge(s, 2f) == VoiceRules.Who.YOU -> { mine = true; strikes = 0; lastMine = t }
                                mine && !VoiceRules.left(s) -> strikes = 0
                                mine && ++strikes >= 2 -> { lastVoiced = lastMine; break }                     // the TV carried on after the user
                                !mine && check.judge(s, 2f) == VoiceRules.Who.OTHER && ++strikes >= 2 -> { if (ignore(t)) continue else { quiet = true; break } }
                            }
                        }
                        val trailing = words(so).lastOrNull()?.let { it in TRAILING } == true
                        val pause = if (trailing) 1800 else 1000
                        if ((t - lastVoiced) * FRAME_MS >= pause) {
                            if (!interrupted && voicedFrames < 5 && words(so).isEmpty()) {
                                // a bump or a click, not speech: keep waiting
                                phase = Phase.WAIT; onset = -1; voicedRun = 0; limit = t
                                rec.reset(); finals.setLength(0); partial = ""
                                if (so != shown) { shown = ""; ui { onPartial("") } }
                                if ((t - waitFrom).toLong() * FRAME_MS > waitMs) { quiet = true; break }
                                continue
                            }
                            if (check != null && !mine && !(interrupted && BargeIn.isJustStop(so))) {
                                val s = check.score(sound(onset, minOf(lastVoiced + 3, onset + 8000 / FRAME_MS)), onset < leadFrames)
                                if (s != null) when (check.judge(s, voicedFrames * FRAME_MS / 1000f)) {
                                    VoiceRules.Who.YOU -> mine = true
                                    VoiceRules.Who.OTHER -> { if (ignore(t)) continue else { quiet = true; break } }
                                    VoiceRules.Who.MAYBE -> Unit
                                }
                            }
                            break
                        }
                        if ((t - onset) * FRAME_MS > 45_000) break
                    }
                }
            }
            if (quiet || onset < 0) return@withContext null
            // the final result repeats what was only partial until now, so [partial] mustn't be added as well
            val rough = (finals.toString() + " " +
                runCatching { JSONObject(rec.finalResult).optString("text") }.getOrDefault("")).replace(Regex("\\s+"), " ").trim()
            val from = onset * FRAME
            val to = minOf(audio.size, (lastVoiced + 8) * FRAME).coerceAtLeast(from)
            Captured(audio.a.copyOfRange(from, to), rough, interrupted, check == null || mine)
        } finally {
            runCatching { mic.close() }
            rec.close()
        }
    }

    /** The microphone: the plain speech-recognition input, or the call input with echo cancelling while she talks. */
    private class Mic(val ar: AudioRecord, val effects: List<AudioEffect>) {
        fun close() {
            runCatching { ar.stop() }
            ar.release()
            effects.forEach { runCatching { it.release() } }
        }
        companion object {
            @SuppressLint("MissingPermission")
            fun open(context: Context, echoCancel: Boolean): Mic {
                val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                val source = if (echoCancel) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION
                var ar = AudioRecord(source, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, RATE))
                if (ar.state != AudioRecord.STATE_INITIALIZED) {
                    ar.release()
                    ar = AudioRecord(MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, RATE))
                    if (ar.state != AudioRecord.STATE_INITIALIZED) { ar.release(); throw IllegalStateException("microphone unavailable") }
                }
                // only echo cancelling (to remove her own voice); no noise suppression or auto-gain, which blur words
                val effects = if (echoCancel && AcousticEchoCanceler.isAvailable())
                    listOfNotNull<AudioEffect>(runCatching { AcousticEchoCanceler.create(ar.audioSessionId)?.apply { enabled = true } }.getOrNull())
                else emptyList()
                MicRoute.attach(context, ar)
                ar.startRecording()
                MicRoute.started(ar)
                return Mic(ar, effects)
            }
        }
    }

    // ---------------------------------------------------------------- writing it down

    /** Which engine wrote down the last thing heard, and what it wrote (for the Voice panel). */
    private val _last = kotlinx.coroutines.flow.MutableStateFlow("")
    val last: kotlinx.coroutines.flow.StateFlow<String> = _last

    /**
     * The user's words. The phone's own recogniser (Google) given Spartan's recording is tried first — it's the
     * most accurate with everyday speech — with Gemini working alongside as the backup, then the offline guess.
     */
    suspend fun transcribe(context: Context, cap: Captured, lastReply: String): String = coroutineScope {
        val pcm = level(cap.audio)
        if (pcm.size < RATE / 4) return@coroutineScope cap.rough
        if (com.masterchief.v2.local.Offline.noInternet(context)) return@coroutineScope withoutInternet(context, pcm, cap.rough)
        val google = Build.VERSION.SDK_INT >= 33 && pipeState(context) >= 0
        val geminiJob = async(start = if (google && pipeState(context) == 1) CoroutineStart.LAZY else CoroutineStart.DEFAULT) {
            withTimeoutOrNull(9000) { com.masterchief.v2.extras.Audio.hear(context, wav(pcm)) }
        }
        if (google) {
            val r = withTimeoutOrNull(pcm.size * 1000L / RATE + 3500) { VoiceIn.fromAudio(context, pcm, RATE) }
            if (r is VoiceIn.Result.Heard) {
                setPipe(context, ok = true)
                geminiJob.cancel()
                _last.value = "Google: " + r.text
                return@coroutineScope r.text
            }
            if (words(cap.rough).size >= 2) setPipe(context, ok = false)
        }
        val g = geminiJob.await()
        if (g != null) { _last.value = "Gemini: " + g.ifBlank { "(nothing)" }; return@coroutineScope g }
        _last.value = "Offline: " + cap.rough
        cap.rough
    }

    /** No internet: the offline ear, listening for commands; then the phone's recogniser, if it has an offline language. */
    private suspend fun withoutInternet(context: Context, pcm: ShortArray, rough: String): String {
        com.masterchief.v2.local.Offline.hear(context, pcm, RATE, rough)?.let { _last.value = "Offline command: $it"; return it }
        if (Build.VERSION.SDK_INT >= 33) {
            val r = withTimeoutOrNull(pcm.size * 1000L / RATE + 2500) { VoiceIn.fromAudio(context, pcm, RATE, offline = true) }
            if (r is VoiceIn.Result.Heard) { _last.value = "Phone, offline: ${r.text}"; return r.text }
        }
        _last.value = "Offline: $rough"
        return rough
    }

    /** Brings very quiet speech up to a normal level (gently, at most ×4, never clipping). */
    private fun level(x: ShortArray): ShortArray {
        if (x.isEmpty()) return x
        var peak = 1
        for (v in x) peak = maxOf(peak, abs(v.toInt()))
        val gain = (0.5f * 32767f / peak).coerceIn(1f, 4f)
        if (gain <= 1.1f) return x
        return ShortArray(x.size) { (x[it] * gain).toInt().coerceIn(-32768, 32767).toShort() }
    }

    /** Records for a few seconds and reports which microphone was really used, and how loud it was. */
    suspend fun micTest(context: Context, choice: String, onStatus: (String) -> Unit): String {
        if (androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            return "Microphone permission is needed first."
        onStatus("Getting the microphone ready…")
        var lost = ""
        val problem = MicRoute.start(context, choice) { lost = it }
        try {
            return kotlinx.coroutines.withContext(Dispatchers.IO) {
                val mic = Mic.open(context, echoCancel = true)
                var peak = 0f
                try {
                    val end = System.currentTimeMillis() + 6_000
                    val buf = ShortArray(RATE / 10)
                    var shown = 0L
                    while (System.currentTimeMillis() < end) {
                        val n = mic.ar.read(buf, 0, buf.size)
                        if (n < 0) break
                        if (n > 0) peak = maxOf(peak, rms(buf, n))
                        kotlinx.coroutines.yield()
                        val left = (end - System.currentTimeMillis()) / 1000 + 1
                        if (left != shown) { shown = left; launch(Dispatchers.Main) { onStatus("🎙 ${MicRoute.line().ifBlank { "Listening" }}\nTalk now, and tap the mic you expect… $left") } }
                    }
                } finally { mic.close() }
                listOf(
                    problem.orEmpty(), lost, MicRoute.line().ifBlank { "Android didn't say which mic was used." },
                    if (peak >= 0.003f) "✓ It heard you (loudest ${"%.3f".format(peak)})" else "✗ It was almost silent"
                ).filter { it.isNotBlank() }.joinToString("\n")
            }
        } finally { MicRoute.stop(context) }
    }

    /**
     * Hearing test: records one sentence and shows what each engine makes of it, so the user can see which hears
     * them best. Returns a short report.
     */
    suspend fun hearingTest(context: Context, onStatus: (String) -> Unit): String {
        val cap = runCatching { capture(context, null, {}, "", true, 8000, 0, {}, { onStatus("Hearing: $it") }) }
            .getOrElse { return "Couldn't open the microphone: ${it.message}" } ?: return "Didn't hear anything — try again and speak a sentence."
        onStatus("Writing it down three ways…")
        val pcm = level(cap.audio)
        val sb = StringBuilder()
        if (Build.VERSION.SDK_INT >= 33) {
            val r = withTimeoutOrNull(pcm.size * 1000L / RATE + 3500) { VoiceIn.fromAudio(context, pcm, RATE) }
            sb.append("GOOGLE (from Spartan's recording): ").append(
                when (r) { is VoiceIn.Result.Heard -> r.text.also { setPipe(context, ok = true) }; else -> "— not supported on this phone (or heard nothing)" }
            ).append("\n\n")
        }
        val g = withTimeoutOrNull(9000) { com.masterchief.v2.extras.Audio.hear(context, wav(pcm)) }
        sb.append("GEMINI: ").append(g?.ifBlank { "(nothing)" } ?: "— no Gemini key, or it failed").append("\n\n")
        sb.append("OFFLINE (rough): ").append(cap.rough.ifBlank { "(nothing)" })
        return sb.toString()
    }

    private fun wav(pcm: ShortArray): ByteArray {
        val data = pcm.size * 2
        val out = ByteArrayOutputStream(44 + data)
        fun i32(v: Int) { out.write(v and 255); out.write(v shr 8 and 255); out.write(v shr 16 and 255); out.write(v shr 24 and 255) }
        fun i16(v: Int) { out.write(v and 255); out.write(v shr 8 and 255) }
        out.write("RIFF".toByteArray()); i32(36 + data); out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray()); i32(16); i16(1); i16(1); i32(RATE); i32(RATE * 2); i16(2); i16(16)
        out.write("data".toByteArray()); i32(data)
        val bytes = ByteArray(data)
        for (i in pcm.indices) { bytes[2 * i] = (pcm[i].toInt() and 255).toByte(); bytes[2 * i + 1] = (pcm[i].toInt() shr 8 and 255).toByte() }
        out.write(bytes)
        return out.toByteArray()
    }

    // Whether the phone's recogniser accepts a recording (Android 13+): 1 yes, 0 not known yet, −1 no.
    private fun pipeState(c: Context) = c.getSharedPreferences("live_ear", 0).getInt("pipe", 0)

    private fun setPipe(c: Context, ok: Boolean) {
        val p = c.getSharedPreferences("live_ear", 0)
        if (ok) { p.edit().putInt("pipe", 1).putInt("fails", 0).apply(); return }
        if (p.getInt("pipe", 0) == 1) return
        val fails = p.getInt("fails", 0) + 1
        p.edit().putInt("fails", fails).putInt("pipe", if (fails >= 2) -1 else 0).apply()
    }
}
