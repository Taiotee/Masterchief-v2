package com.masterchief.v2.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.masterchief.v2.conversation.Persona
import com.masterchief.v2.data.SecuritySettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Recognizer
import org.vosk.SpeakerModel
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Voice signature. Each spoken phrase is recorded whole (start to end of speech), then turned into
 * two "voice vectors":
 *  - x: the offline speaker-recognition model's vector (best, but it can refuse very short clips), and
 *  - s: a voice-timbre fingerprint computed here (MFCC statistics) that always works.
 * The user records a few wake phrases to build a voiceprint; the wake word then only answers when a new
 * phrase is close enough to it. Everything runs on the phone.
 *
 * This is a convenience filter (stops the TV or other people waking Cortana), not a lock:
 * a recording of the user could pass it. Sensitive actions use the fingerprint instead.
 */
object VoicePrint {

    private const val MODEL_NAME = "vosk-model-spk-0.4"
    private const val MODEL_URL = "https://alphacephei.com/vosk/models/$MODEL_NAME.zip"
    private const val FILE = "voiceprint2.json"
    private const val RATE = 16000

    /** The phrases recorded during enrolment (same kind of audio as the wake word). */
    val PROMPTS = listOf("Hey Cortana", "Master Chief", "Hey Cortana", "Chief", "Cortana", "Master Chief")

    // ---------------- speaker model ----------------

    private val _model = MutableStateFlow<WakeWord.ModelState>(WakeWord.ModelState.Missing)
    val modelState: StateFlow<WakeWord.ModelState> = _model.asStateFlow()

    private fun modelDir(context: Context) = ModelFiles.dir(context, MODEL_NAME)
    private fun modelPresent(context: Context) = modelDir(context).let { it.isDirectory && (it.list()?.size ?: 0) >= 2 }

    fun refresh(context: Context) {
        if (_model.value is WakeWord.ModelState.Downloading) return
        _model.value = if (modelPresent(context)) WakeWord.ModelState.Ready else WakeWord.ModelState.Missing
        _print.value = load(context)
    }

    suspend fun download(context: Context) {
        if (_model.value is WakeWord.ModelState.Downloading) return
        _model.value = WakeWord.ModelState.Downloading(0f)
        _model.value = try {
            ModelFiles.fetch(context, MODEL_URL, MODEL_NAME, 13_500_000L) { _model.value = WakeWord.ModelState.Downloading(it) }
            if (modelPresent(context)) WakeWord.ModelState.Ready else WakeWord.ModelState.Failed("Model files missing after unpacking")
        } catch (e: Exception) {
            WakeWord.ModelState.Failed(e.message ?: "Download failed")
        }
    }

    private var speaker: SpeakerModel? = null

    @Synchronized
    private fun speakerModel(context: Context): SpeakerModel? {
        if (!modelPresent(context)) return null
        return speaker ?: runCatching { SpeakerModel(modelDir(context).absolutePath) }.getOrNull()?.also { speaker = it }
    }

    // ---------------- voice vectors ----------------

    /** One phrase's voice: [x] from the speaker model (may be null), [s] the built-in timbre fingerprint. */
    class Vec(val x: DoubleArray?, val s: DoubleArray)

    /** Turns a clip of 16 kHz audio into a voice vector (null if there's too little speech). Blocking. */
    fun embed(context: Context, pcm: ShortArray, len: Int): Vec? {
        val s = timbre(pcm, len) ?: return null
        val x = runCatching { xvector(context, pcm, len) }.getOrNull()
        return Vec(x, s)
    }

    /** The speaker model's vector, averaged over every stretch of speech in the clip. */
    private fun xvector(context: Context, pcm: ShortArray, len: Int): DoubleArray? {
        val spk = speakerModel(context) ?: return null
        val m = WakeWord.loadModel(context) ?: return null
        val rec = Recognizer(m, RATE.toFloat())
        try {
            rec.setSpeakerModel(spk)
            val pad = ShortArray(RATE / 4)
            val parts = mutableListOf<Pair<DoubleArray, Int>>()
            fun take(json: String) {
                val o = runCatching { JSONObject(json) }.getOrNull() ?: return
                val v = o.optJSONArray("spk")?.toDoubles()?.takeIf { it.isNotEmpty() } ?: return
                parts += v to o.optInt("spk_frames", 10).coerceAtLeast(1)
            }
            if (rec.acceptWaveForm(pad, pad.size)) take(rec.result)
            var i = 0
            while (i < len) {
                val n = minOf(1600, len - i)
                val chunk = pcm.copyOfRange(i, i + n)
                if (rec.acceptWaveForm(chunk, n)) take(rec.result)
                i += n
            }
            if (rec.acceptWaveForm(pad, pad.size)) take(rec.result)
            take(rec.finalResult)
            if (parts.isEmpty()) return null
            val total = parts.sumOf { it.second }.toDouble()
            val out = DoubleArray(parts.first().first.size)
            parts.forEach { (v, w) -> for (k in out.indices) if (k < v.size) out[k] += v[k] * w / total }
            return out
        } finally {
            rec.close()
        }
    }

    // ---- built-in timbre fingerprint: mean and spread of MFCCs over the voiced frames ----

    private const val FRAME = 400       // 25 ms
    private const val HOP = 160         // 10 ms
    private const val NFFT = 512
    private const val BANDS = 32
    private const val CEPS = 19

    private val window by lazy { DoubleArray(FRAME) { 0.54 - 0.46 * cos(2 * PI * it / (FRAME - 1)) } }
    private val melBank: Array<DoubleArray> by lazy {
        fun mel(f: Double) = 2595 * log10(1 + f / 700)
        fun hz(m: Double) = 700 * (Math.pow(10.0, m / 2595) - 1)
        val lo = mel(100.0); val hi = mel(7600.0)
        val pts = DoubleArray(BANDS + 2) { hz(lo + (hi - lo) * it / (BANDS + 1)) * NFFT / RATE }
        Array(BANDS) { b ->
            DoubleArray(NFFT / 2 + 1) { k ->
                val l = pts[b]; val c = pts[b + 1]; val r = pts[b + 2]
                when {
                    k < l || k > r -> 0.0
                    k <= c -> (k - l) / (c - l).coerceAtLeast(1e-9)
                    else -> (r - k) / (r - c).coerceAtLeast(1e-9)
                }
            }
        }
    }
    private val dct: Array<DoubleArray> by lazy {
        Array(CEPS) { c -> DoubleArray(BANDS) { b -> cos(PI * (c + 1) * (b + 0.5) / BANDS) } }
    }

    private fun timbre(pcm: ShortArray, len: Int): DoubleArray? {
        if (len < FRAME * 4) return null
        val nFrames = (len - FRAME) / HOP + 1
        val energy = DoubleArray(nFrames)
        val ceps = Array(nFrames) { DoubleArray(CEPS) }
        val re = DoubleArray(NFFT); val im = DoubleArray(NFFT)
        val logMel = DoubleArray(BANDS)
        for (f in 0 until nFrames) {
            val off = f * HOP
            var e = 0.0
            for (i in 0 until NFFT) {
                if (i < FRAME) {
                    val cur = pcm[off + i].toDouble()
                    val prev = if (i > 0) pcm[off + i - 1].toDouble() else cur
                    re[i] = (cur - 0.97 * prev) * window[i]
                    e += cur * cur
                } else re[i] = 0.0
                im[i] = 0.0
            }
            energy[f] = 10 * log10(e / FRAME + 1e-9)
            fft(re, im)
            for (b in 0 until BANDS) {
                var sum = 0.0
                val w = melBank[b]
                for (k in 0..NFFT / 2) if (w[k] != 0.0) sum += w[k] * (re[k] * re[k] + im[k] * im[k])
                logMel[b] = ln(sum + 1e-6)
            }
            for (c in 0 until CEPS) {
                var v = 0.0
                for (b in 0 until BANDS) v += dct[c][b] * logMel[b]
                ceps[f][c] = v
            }
        }
        val maxE = energy.maxOrNull() ?: return null
        val voiced = (0 until nFrames).filter { energy[it] > maxE - 22 && energy[it] > 42 }
        if (voiced.size < 15) return null
        val mean = DoubleArray(CEPS); val sd = DoubleArray(CEPS)
        voiced.forEach { f -> for (c in 0 until CEPS) mean[c] += ceps[f][c] / voiced.size }
        voiced.forEach { f -> for (c in 0 until CEPS) { val d = ceps[f][c] - mean[c]; sd[c] += d * d / voiced.size } }
        // higher coefficients are naturally small: lift them so each counts
        return DoubleArray(CEPS * 2) { i ->
            if (i < CEPS) mean[i] * (1 + i * 0.35) else sqrt(sd[i - CEPS]) * (1 + (i - CEPS) * 0.35) * 0.5
        }
    }

    private fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { val tr = re[i]; re[i] = re[j]; re[j] = tr; val ti = im[i]; im[i] = im[j]; im[j] = ti }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * PI / len
            val wr = cos(ang); val wi = kotlin.math.sin(ang)
            var i = 0
            while (i < n) {
                var cr = 1.0; var ci = 0.0
                for (k in 0 until len / 2) {
                    val ur = re[i + k]; val ui = im[i + k]
                    val vr = re[i + k + len / 2] * cr - im[i + k + len / 2] * ci
                    val vi = re[i + k + len / 2] * ci + im[i + k + len / 2] * cr
                    re[i + k] = ur + vr; im[i + k] = ui + vi
                    re[i + k + len / 2] = ur - vr; im[i + k + len / 2] = ui - vi
                    val nr = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = nr
                }
                i += len
            }
            len = len shl 1
        }
    }

    // ---------------- voiceprint ----------------

    class Kind(val samples: List<DoubleArray>, val mean: DoubleArray, val selfMax: Double, val selfMean: Double)
    class Print(val x: Kind?, val s: Kind, val created: Long) {
        val count get() = s.samples.size
    }

    private val _print = MutableStateFlow<Print?>(null)
    val print: StateFlow<Print?> = _print.asStateFlow()

    private fun load(context: Context): Print? = runCatching {
        val f = File(context.filesDir, FILE)
        if (!f.exists()) return null
        val o = JSONObject(f.readText())
        fun list(key: String) = o.optJSONArray(key)?.let { a -> (0 until a.length()).map { a.getJSONArray(it).toDoubles() } }
        val s = list("s") ?: return null
        val x = list("x")?.takeIf { it.size == s.size }
        Print(x?.let { kind(it) }, kind(s), o.optLong("created"))
    }.getOrNull()

    fun delete(context: Context) {
        File(context.filesDir, FILE).delete()
        File(context.filesDir, "voiceprint.json").delete()
        _print.value = null
    }

    private fun kind(samples: List<DoubleArray>): Kind {
        val mean = mean(samples)
        // how far each sample sits from the others: the natural spread of the user's own voice
        val self = samples.indices.map { i ->
            val others = samples.filterIndexed { j, _ -> j != i }
            if (others.isEmpty()) 0.0 else cosineDistance(samples[i], mean(others))
        }
        return Kind(samples, mean, self.maxOrNull() ?: 0.0, if (self.isEmpty()) 0.0 else self.average())
    }

    fun enroll(context: Context, samples: List<Vec>): Print {
        val xs = samples.mapNotNull { it.x }
        val p = Print(if (xs.size == samples.size && xs.size >= 3) kind(xs) else null, kind(samples.map { it.s }), System.currentTimeMillis())
        val o = JSONObject().put("created", p.created)
            .put("s", JSONArray().apply { p.s.samples.forEach { put(JSONArray(it.toList())) } })
        p.x?.let { k -> o.put("x", JSONArray().apply { k.samples.forEach { put(JSONArray(it.toList())) } }) }
        File(context.filesDir, FILE).writeText(o.toString())
        _print.value = p
        return p
    }

    /**
     * How close a phrase is to the voiceprint: (distance, limit) — it matches when distance ≤ limit.
     * Uses the speaker model's vector when both sides have one, otherwise the timbre fingerprint.
     */
    fun score(p: Print, v: Vec, strictness: Float): Pair<Double, Double> {
        val st = strictness.coerceIn(0f, 1f).toDouble()
        val px = p.x
        val vx = v.x
        // the timbre check
        val sFactor = 1.7 - 0.7 * st  // 1.7 … 1.0
        val sBase = maxOf(p.s.selfMax, p.s.selfMean * 1.6) + 0.004
        val sD = cosineDistance(v.s, p.s.mean)
        val sLim = (sBase * sFactor).coerceIn(0.006, 0.6)
        var (d, lim) = if (px != null && vx != null) {
            val factor = 1.45 - 0.6 * st // 1.45 … 0.85
            // A ceiling for each strictness: one noisy enrolment phrase used to stretch the limit so far that almost
            // any voice passed, even on Strict.
            val cap = 0.70 - 0.25 * st   // relaxed 0.70 · balanced 0.58 · strict 0.45
            cosineDistance(vx, px.mean) to minOf((px.selfMax + 0.06) * factor, cap).coerceAtLeast(0.15)
        } else sD to sLim
        // Strict: both checks must agree
        if (px != null && vx != null && st >= 0.67 && sD > sLim) d = maxOf(d, lim + 0.001)
        // A voice the user said wasn't them: anything closer to it than to the user is turned away
        if (closerToNotMe(p, v)) d = maxOf(d, lim + 0.001)
        return d to lim
    }

    // ---------------- "That wasn't me" ----------------

    private const val NOT_ME = "voice_not_me.json"

    /** The voice that last woke Cortana or Chief, so the user can say it wasn't them. */
    @Volatile var lastWake: Vec? = null
    @Volatile var lastWakeAt = 0L
    @Volatile private var notMe: List<Vec>? = null

    private fun notMeList(context: Context): List<Vec> = notMe ?: runCatching {
        val f = File(context.filesDir, NOT_ME)
        if (!f.exists()) return@runCatching emptyList()
        val a = JSONArray(f.readText())
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            Vec(o.optJSONArray("x")?.toDoubles(), o.getJSONArray("s").toDoubles())
        }
    }.getOrDefault(emptyList()).also { notMe = it }

    private var appContext: Context? = null

    private fun closerToNotMe(p: Print, v: Vec): Boolean {
        val c = appContext ?: return false
        val negs = notMeList(c)
        if (negs.isEmpty()) return false
        val px = p.x; val vx = v.x
        return if (px != null && vx != null) {
            val mine = cosineDistance(vx, px.mean)
            negs.any { n -> n.x != null && cosineDistance(vx, n.x) < mine }
        } else {
            val mine = cosineDistance(v.s, p.s.mean)
            negs.any { n -> cosineDistance(v.s, n.s) < mine }
        }
    }

    /** The last wake-up wasn't the user (a video, the TV, someone else): remember that voice and turn it away. */
    fun markNotMe(context: Context): String {
        val v = lastWake
        if (v == null || System.currentTimeMillis() - lastWakeAt > 30 * 60_000L)
            return "There's no recent wake-up to learn from. Next time it wakes for someone else, say \"that wasn't me\" straight away."
        val list = (notMeList(context) + v).takeLast(30)
        val a = JSONArray()
        list.forEach { n -> a.put(JSONObject().put("s", JSONArray(n.s.toList())).apply { n.x?.let { put("x", JSONArray(it.toList())) } }) }
        File(context.filesDir, NOT_ME).writeText(a.toString())
        notMe = list
        lastWake = null
        return "Got it — that voice won't wake me again. (${list.size} voice${if (list.size == 1) "" else "s"} learned so far.)"
    }

    fun notMeCount(context: Context) = notMeList(context).size
    fun clearNotMe(context: Context) { File(context.filesDir, NOT_ME).delete(); notMe = emptyList() }

    /** What the wake word needs to check a voice. */
    class Lock(val print: Print, val strictness: Float, val key: String) {
        /** [mediaPlaying]: the phone itself is playing sound (a video, music): always the strictest check then. */
        fun check(v: Vec, mediaPlaying: Boolean = false) = score(print, v, if (mediaPlaying) 1f else strictness)
    }

    /** The active voice lock, or null if it's off or not set up. */
    fun lockFor(context: Context, sec: SecuritySettings): Lock? {
        appContext = context.applicationContext
        if (!sec.voiceLock) return null
        val p = _print.value ?: load(context)?.also { _print.value = it } ?: return null
        return Lock(p, sec.voiceStrictness, "${p.created}:${"%.2f".format(sec.voiceStrictness)}")
    }

    // ---------------- recording one phrase ----------------

    sealed interface Capture {
        data class Ok(val text: String, val vector: Vec, val persona: Persona?) : Capture
        data class Failed(val reason: String) : Capture
    }

    /**
     * Records one phrase: waits for speech, keeps going until you stop talking (or [maxMs]), then
     * works out its voice vector from the whole clip. The caller must pause the wake word first.
     */
    suspend fun capture(context: Context, maxMs: Long = 6000, onLevel: (Float) -> Unit = {}): Capture = withContext(Dispatchers.IO) {
        val (clip, problem) = record(context, maxMs, onLevel = onLevel)
        if (clip == null) return@withContext Capture.Failed(problem)
        val vec = embed(context, clip, clip.size) ?: return@withContext Capture.Failed("Too short or too quiet — say the whole phrase clearly")
        val text = runCatching { phrase(context, clip) }.getOrDefault("")
        Capture.Ok(text, vec, WakeWord.personaIn(text))
    }

    /** The sound of one phrase, or null and why not. [quiet]: how many tenths of a second of silence end it. */
    @SuppressLint("MissingPermission")
    suspend fun record(
        context: Context, maxMs: Long, quiet: Int = 8, source: Int = MediaRecorder.AudioSource.VOICE_RECOGNITION, route: Boolean = false, onLevel: (Float) -> Unit = {},
    ): Pair<ShortArray?, String> = withContext(Dispatchers.IO) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            return@withContext null to ("Microphone permission is off")
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val ar = AudioRecord(source, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, 8192))
        val chunks = mutableListOf<ShortArray>()
        var startChunk = -1
        var lastLoud = -1
        var loudCount = 0
        try {
            if (ar.state != AudioRecord.STATE_INITIALIZED) return@withContext null to ("Microphone is busy — close other apps using it")
            if (route) MicRoute.attach(context, ar)               // the earbuds' mic, opened by the caller
            ar.startRecording()
            if (route) MicRoute.started(ar)
            val end = System.currentTimeMillis() + maxMs
            var noise = 0.0
            while (System.currentTimeMillis() < end) {
                ensureActive()
                val buf = ShortArray(1600) // 100 ms
                val n = ar.read(buf, 0, buf.size)
                if (n <= 0) continue
                val chunk = if (n == buf.size) buf else buf.copyOf(n)
                chunks += chunk
                var sum = 0.0
                for (s in chunk) sum += s * s.toDouble()
                val rms = sqrt(sum / n)
                onLevel((rms / 5000.0).toFloat().coerceIn(0f, 1f))
                val idx = chunks.size - 1
                if (idx < 3) { noise = maxOf(noise, rms); continue }     // first 300 ms: learn the room's noise
                val threshold = maxOf(noise * 2.5, 300.0)
                if (rms > threshold) {
                    if (startChunk < 0) startChunk = idx
                    lastLoud = idx; loudCount++
                } else if (startChunk >= 0 && idx - lastLoud >= quiet) break   // quiet after speaking
            }
        } catch (e: Exception) {
            return@withContext null to (e.message ?: "Recording failed")
        } finally {
            runCatching { ar.stop() }
            ar.release()
        }
        onLevel(0f)
        if (startChunk < 0) return@withContext null to ("Didn't hear you — speak a little louder, about a hand's length from the phone")
        if (loudCount < 3) return@withContext null to ("Too short — say the whole phrase, a bit slower")
        val from = maxOf(0, startChunk - 3)
        val to = minOf(chunks.size, lastLoud + 4)
        val parts = chunks.subList(from, to)
        val clip = ShortArray(parts.sumOf { it.size })
        var o = 0
        parts.forEach { c -> c.copyInto(clip, o); o += c.size }
        clip to ""
    }

    /** Cuts a clip down to the stretch with speech in it (as enrolment does), so room noise doesn't count. */
    fun trimSpeech(clip: ShortArray): ShortArray {
        val n = clip.size / 1600
        if (n < 4) return clip
        val rms = DoubleArray(n) { c ->
            var sum = 0.0
            for (i in c * 1600 until (c + 1) * 1600) sum += clip[i] * clip[i].toDouble()
            sqrt(sum / 1600)
        }
        val noise = rms.sorted()[n / 5]
        val threshold = maxOf(noise * 2.5, 300.0)
        val loud = rms.indices.filter { rms[it] > threshold }
        if (loud.isEmpty()) return clip
        val from = maxOf(0, loud.first() - 3) * 1600
        val to = minOf(n, loud.last() + 4) * 1600
        return clip.copyOfRange(from, to)
    }

    /** Which wake phrase was said in a clip ("" if unsure). */
    private fun phrase(context: Context, clip: ShortArray): String {
        val m = WakeWord.loadModel(context) ?: return ""
        val rec = Recognizer(m, RATE.toFloat(), WakeWord.GRAMMAR)
        try {
            val texts = mutableListOf<String>()
            var i = 0
            while (i < clip.size) {
                val n = minOf(1600, clip.size - i)
                if (rec.acceptWaveForm(clip.copyOfRange(i, i + n), n)) texts += JSONObject(rec.result).optString("text")
                i += n
            }
            texts += JSONObject(rec.finalResult).optString("text")
            return texts.filter { it.isNotBlank() && it != "[unk]" }.joinToString(" ")
        } finally {
            rec.close()
        }
    }

    // ---------------- maths ----------------

    private fun JSONArray.toDoubles() = DoubleArray(length()) { getDouble(it) }

    private fun mean(vs: List<DoubleArray>): DoubleArray {
        val out = DoubleArray(vs.first().size)
        vs.forEach { v -> for (i in out.indices) out[i] += v[i] / vs.size }
        return out
    }

    fun cosineDistance(a: DoubleArray, b: DoubleArray): Double {
        var dot = 0.0; var na = 0.0; var nb = 0.0
        for (i in 0 until minOf(a.size, b.size)) { dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
        if (na == 0.0 || nb == 0.0) return 1.0
        return 1.0 - dot / (sqrt(na) * sqrt(nb))
    }
}
