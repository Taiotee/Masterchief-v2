package com.masterchief.v2.voice

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.voice.VoiceRules.Who
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.FloatBuffer
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Knows the user's voice during a conversation, not just at the wake word: whoever talks is checked before they're
 * listened to ([VoiceRules]). The engine (3D-Speaker CAM++, Apache 2.0) runs on the phone; no sound leaves it for this.
 * It's a filter, not a lock: a recording of the user could pass.
 */
object VoiceId {
    private const val URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx"
    private const val SHA = "53cab20ba8f2eb2f6e2d89ecc18e88ef3222169b61b4419cbc13666744a4574b"
    private const val SIZE = 28_281_165L

    /** Read aloud to teach it: everyday sentences, a few seconds each. */
    val PROMPTS = listOf(
        "Good morning. What's the weather like today, and do I have any new messages?",
        "Open my calendar and tell me what I have planned for the rest of the week.",
        "Send a message to my brother and tell him I'll be home around half past seven.",
        "Remind me tomorrow evening to pay the electricity bill and buy some bread.",
        "Yes, that's right, please go ahead and send it now. Thank you very much.",
    )

    private fun file(c: Context) = File(File(c.filesDir, "voiceid").apply { mkdirs() }, "campplus.onnx")
    private fun saved(c: Context) = File(c.filesDir, "voiceid.json")

    private val _model = MutableStateFlow<WakeWord.ModelState>(WakeWord.ModelState.Missing)
    val model: StateFlow<WakeWord.ModelState> = _model.asStateFlow()

    /** The user's voice: one vector per sentence read aloud. */
    private val _print = MutableStateFlow<List<FloatArray>?>(null)
    val print: StateFlow<List<FloatArray>?> = _print.asStateFlow()

    /** The user's voice through their earbuds, by the earbuds' name. */
    private val _buds = MutableStateFlow<Map<String, List<FloatArray>>>(emptyMap())
    val buds: StateFlow<Map<String, List<FloatArray>>> = _buds.asStateFlow()
    private fun savedBuds(c: Context) = File(c.filesDir, "voiceid_buds.json")

    /** The last voice checked in a conversation, for the settings page. */
    private val _last = MutableStateFlow("")
    val last: StateFlow<String> = _last.asStateFlow()

    fun refresh(c: Context) {
        if (_model.value !is WakeWord.ModelState.Downloading)
            _model.value = if (file(c).length() == SIZE) WakeWord.ModelState.Ready else WakeWord.ModelState.Missing
        if (_buds.value.isEmpty()) runCatching {
            val o = JSONObject(savedBuds(c).takeIf { it.exists() }?.readText() ?: "{}")
            _buds.value = o.keys().asSequence().associateWith { k -> vectors(o.getJSONArray(k)) }.filterValues { it.size >= 3 }
        }
        if (_print.value == null) _print.value = runCatching {
            val a = JSONObject(saved(c).takeIf { it.exists() }?.readText() ?: return).getJSONArray("v")
            vectors(a)
        }.getOrNull()?.takeIf { it.size >= 3 }
    }

    private fun vectors(a: JSONArray) = (0 until a.length()).map { i -> a.getJSONArray(i).let { v -> FloatArray(v.length()) { v.getDouble(it).toFloat() } } }
    private fun json(l: List<FloatArray>) = JSONArray().apply { l.forEach { v -> put(JSONArray(v.map { it.toDouble() })) } }

    suspend fun download(c: Context) = withContext(Dispatchers.IO) {
        if (_model.value is WakeWord.ModelState.Downloading) return@withContext
        _model.value = WakeWord.ModelState.Downloading(0f)
        val part = File(c.cacheDir, "voiceid.part")
        _model.value = try {
            val client = OkHttpClient.Builder().addInterceptor(com.masterchief.v2.ai.ApiSwitch.interceptor).readTimeout(60, TimeUnit.SECONDS).build()
            val md = MessageDigest.getInstance("SHA-256")
            client.newCall(Request.Builder().url(URL).build()).execute().use { r ->
                if (!r.isSuccessful) throw IllegalStateException("Download failed (${r.code})")
                val input = r.body?.byteStream() ?: throw IllegalStateException("Empty download")
                part.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024); var read = 0L
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        out.write(buf, 0, n); md.update(buf, 0, n); read += n
                        _model.value = WakeWord.ModelState.Downloading((read.toFloat() / SIZE).coerceIn(0f, 0.99f))
                    }
                }
            }
            if (md.digest().joinToString("") { "%02x".format(it) } != SHA) throw IllegalStateException("The download was damaged. Try again")
            synchronized(this@VoiceId) { session = null }
            part.copyTo(file(c), overwrite = true)
            WakeWord.ModelState.Ready
        } catch (e: kotlinx.coroutines.CancellationException) {
            _model.value = WakeWord.ModelState.Missing
            throw e
        } catch (e: Exception) {
            WakeWord.ModelState.Failed(e.message ?: "Download failed")
        } finally { part.delete() }
    }

    private var session: OrtSession? = null

    @Synchronized private fun engine(c: Context): OrtSession? {
        session?.let { return it }
        val f = file(c)
        if (f.length() != SIZE) return null
        return OrtEnvironment.getEnvironment().createSession(f.absolutePath, OrtSession.SessionOptions().apply { setIntraOpNumThreads(2) }).also { session = it }
    }

    /** The voice in a clip of 16 kHz sound, or null if it's too short or the engine doesn't work. Blocking. */
    fun embed(c: Context, pcm: ShortArray): FloatArray? = try {
        val f = VoiceRules.features(pcm)
        val s = if (f.isEmpty()) null else engine(c)
        if (s == null) null
        else OnnxTensor.createTensor(OrtEnvironment.getEnvironment(), FloatBuffer.wrap(f), longArrayOf(1, (f.size / VoiceRules.BANDS).toLong(), VoiceRules.BANDS.toLong())).use { t ->
            s.run(mapOf("x" to t)).use { r -> (r[0] as OnnxTensor).floatBuffer.let { b -> VoiceRules.unit(FloatArray(b.remaining()).also { b.get(it) }) } }
        }
    } catch (e: Throwable) {          // a missing or broken native library is an Error
        _last.value = "The voice engine failed: ${e.message?.take(120)}"
        null
    }

    fun save(c: Context, samples: List<FloatArray>) {
        saved(c).writeText(JSONObject().put("v", json(samples)).toString())
        _print.value = samples
    }

    /** Their voice through the earbuds called [name], added to the recording made with the phone. */
    fun saveBuds(c: Context, name: String, samples: List<FloatArray>) {
        val all = _buds.value + (name to samples)
        savedBuds(c).writeText(JSONObject().apply { all.forEach { (k, v) -> put(k, json(v)) } }.toString())
        _buds.value = all
    }

    fun delete(c: Context) { saved(c).delete(); savedBuds(c).delete(); _print.value = null; _buds.value = emptyMap() }

    /** Checks one conversation. [score] is null when it can't tell (then nobody is locked out, but nothing can be approved). */
    class Check(private val c: Context, print: List<FloatArray>, val strict: Float) {
        private val me = VoiceRules.mean(print)
        /** When the user was last recognised for certain. Starts at the wake word, if that was checked. */
        @Volatile var knownAt: Long? = VoicePrint.lastWakeAt.takeIf { System.currentTimeMillis() - it < 30_000L }

        /** While true, what's heard was recorded with the phone although the earbuds are on by now. */
        @Volatile var byPhone = false

        fun score(pcm: ShortArray): Float? = score(pcm, byPhone)
        fun score(pcm: ShortArray, phone: Boolean): Float? = through(pcm, if (phone) null else MicRoute.earbuds())
        private fun through(pcm: ShortArray, ears: String?): Float? = embed(c, pcm)?.let { v ->
            val s = VoiceRules.dot(me, v)
            if (ears == null) return@let s
            val own = _buds.value[ears]?.let { VoiceRules.mean(it) }
            VoiceRules.viaEarbuds(s, own?.let { VoiceRules.dot(it, v) }, own?.let { VoiceRules.dot(it, me) } ?: 1f, VoiceRules.narrow(pcm))
        }?.also { s ->
            _last.value = "Last voice heard: ${VoiceRules.percent(s)}% you" + (if (ears != null) ", through $ears" else "") + (if (VoiceRules.judge(s, 2f, strict, null) == Who.OTHER) " (not enough)" else "")
        }

        fun judge(score: Float, seconds: Float): Who {
            val now = System.currentTimeMillis()
            return VoiceRules.judge(score, seconds, strict, knownAt?.let { now - it }).also { if (it == Who.YOU) knownAt = now }
        }

        internal fun gate() = VoiceRules.Gate(strict, knownAt, System::currentTimeMillis, ::score)
        fun warm() { runCatching { engine(c) } }
    }

    /** The check for a conversation, or null when it's off or the user's voice hasn't been recorded for it. */
    suspend fun check(c: Context): Check? {
        val sec = SpartanApp.instance.settings.current().security
        if (!sec.voiceTalk) return null
        refresh(c)
        val p = _print.value ?: return null
        return if (_model.value == WakeWord.ModelState.Ready) Check(c.applicationContext, p, sec.voiceStrictness) else null
    }

    const val IGNORED = "Not your voice, so I ignored it"
}
