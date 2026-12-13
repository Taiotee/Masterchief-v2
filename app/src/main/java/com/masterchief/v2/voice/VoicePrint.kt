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
import kotlin.math.sqrt

/**
 * Voice signature. A small offline speaker-recognition model turns each spoken phrase into
 * a "voice vector"; the user records a few wake phrases to build their voiceprint, and the
 * wake word then only answers when a new phrase is close enough to it. Runs on the phone.
 *
 * This is a convenience filter (stops the TV or other people waking Cortana), not a lock:
 * a recording of the user could pass it. Sensitive actions use the fingerprint instead.
 */
object VoicePrint {

    private const val MODEL_NAME = "vosk-model-spk-0.4"
    private const val MODEL_URL = "https://alphacephei.com/vosk/models/$MODEL_NAME.zip"
    private const val FILE = "voiceprint.json"

    /** The phrases recorded during enrolment (same kind of audio as the wake word). */
    val PROMPTS = listOf("Hey Cortana", "Master Chief", "Cortana", "Chief", "Hey Cortana", "Master Chief")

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
        return speaker ?: SpeakerModel(modelDir(context).absolutePath).also { speaker = it }
    }

    // ---------------- voiceprint ----------------

    data class Print(val samples: List<DoubleArray>, val mean: DoubleArray, val selfMax: Double, val created: Long)

    private val _print = MutableStateFlow<Print?>(null)
    val print: StateFlow<Print?> = _print.asStateFlow()

    private fun load(context: Context): Print? = runCatching {
        val f = File(context.filesDir, FILE)
        if (!f.exists()) return null
        val o = JSONObject(f.readText())
        val samples = o.getJSONArray("samples").let { a -> (0 until a.length()).map { a.getJSONArray(it).toDoubles() } }
        build(samples, o.optLong("created"))
    }.getOrNull()

    private fun save(context: Context, p: Print) {
        val o = JSONObject()
            .put("samples", JSONArray().apply { p.samples.forEach { put(JSONArray(it.toList())) } })
            .put("created", p.created)
        File(context.filesDir, FILE).writeText(o.toString())
    }

    fun delete(context: Context) {
        File(context.filesDir, FILE).delete()
        _print.value = null
    }

    private fun build(samples: List<DoubleArray>, created: Long): Print {
        val mean = mean(samples)
        // How far each sample sits from the others: the natural spread of the user's own voice.
        val self = samples.indices.map { i ->
            val others = samples.filterIndexed { j, _ -> j != i }
            if (others.isEmpty()) 0.0 else cosineDistance(samples[i], mean(others))
        }
        return Print(samples, mean, self.maxOrNull() ?: 0.0, created)
    }

    fun enroll(context: Context, samples: List<DoubleArray>): Print {
        val p = build(samples, System.currentTimeMillis())
        save(context, p)
        _print.value = p
        return p
    }

    /** The acceptance limit for a strictness of 0 (relaxed) … 1 (strict). */
    fun limit(p: Print, strictness: Float): Double {
        val factor = 1.45 - 0.6 * strictness.coerceIn(0f, 1f) // 1.45 … 0.85
        return ((p.selfMax + 0.06) * factor).coerceIn(0.12, 0.85)
    }

    /** What the wake word needs to check a voice. */
    class Lock(val model: SpeakerModel, val mean: DoubleArray, val limit: Double, val key: String) {
        fun distance(v: DoubleArray) = cosineDistance(v, mean)
    }

    /** The active voice lock, or null if it's off or not set up. */
    fun lockFor(context: Context, sec: SecuritySettings): Lock? {
        if (!sec.voiceLock) return null
        val p = _print.value ?: load(context)?.also { _print.value = it } ?: return null
        val m = runCatching { speakerModel(context) }.getOrNull() ?: return null
        val limit = limit(p, sec.voiceStrictness)
        return Lock(m, p.mean, limit, "${p.created}:${"%.3f".format(limit)}")
    }

    // ---------------- recording one phrase ----------------

    sealed interface Capture {
        data class Ok(val text: String, val vector: DoubleArray, val persona: Persona?) : Capture
        data class Failed(val reason: String) : Capture
    }

    fun vectorOf(result: JSONObject): DoubleArray? =
        result.optJSONArray("spk")?.toDoubles()?.takeIf { it.isNotEmpty() && result.optInt("spk_frames", 100) >= 20 }

    /**
     * Records one wake phrase (up to [maxMs]) and returns its voice vector.
     * The caller must pause the wake word first (the microphone can't be shared).
     */
    @SuppressLint("MissingPermission")
    suspend fun capture(context: Context, maxMs: Long = 4500, onLevel: (Float) -> Unit = {}): Capture = withContext(Dispatchers.IO) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            return@withContext Capture.Failed("Microphone permission is off")
        val m = WakeWord.loadModel(context) ?: return@withContext Capture.Failed("Install the wake word engine first (Systems → Voice)")
        val spk = speakerModel(context) ?: return@withContext Capture.Failed("Install the voice signature engine first")
        val rec = Recognizer(m, 16000f, WakeWord.GRAMMAR)
        rec.setSpeakerModel(spk)
        val minBuf = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val ar = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, 8192))
        try {
            if (ar.state != AudioRecord.STATE_INITIALIZED) return@withContext Capture.Failed("Microphone is busy")
            ar.startRecording()
            val buf = ShortArray(1600) // 100 ms
            val end = System.currentTimeMillis() + maxMs
            var result: JSONObject? = null
            while (System.currentTimeMillis() < end) {
                ensureActive()
                val n = ar.read(buf, 0, buf.size)
                if (n <= 0) continue
                var sum = 0.0
                for (i in 0 until n) sum += buf[i] * buf[i].toDouble()
                onLevel((sqrt(sum / n) / 6000.0).toFloat().coerceIn(0f, 1f))
                if (rec.acceptWaveForm(buf, n)) {
                    val r = JSONObject(rec.result)
                    if (r.optString("text").isNotBlank() && r.has("spk")) { result = r; break }
                }
            }
            val r = result ?: JSONObject(rec.finalResult)
            val text = r.optString("text")
            val v = vectorOf(r)
            when {
                text.isBlank() || text == "[unk]" -> Capture.Failed("Didn't catch a wake phrase — say it clearly")
                v == null -> Capture.Failed("Too short — say the whole phrase")
                else -> Capture.Ok(text, v, WakeWord.personaIn(text))
            }
        } catch (e: Exception) {
            Capture.Failed(e.message ?: "Recording failed")
        } finally {
            runCatching { ar.stop() }
            ar.release()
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
