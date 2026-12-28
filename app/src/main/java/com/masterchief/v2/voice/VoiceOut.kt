package com.masterchief.v2.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.masterchief.v2.conversation.Persona
import com.masterchief.v2.data.VoiceSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Text-to-speech for Cortana and Master Chief. Speech is synthesised to a file with the
 * phone's TTS engine, run through each character's effect chain (Cortana: holographic
 * chorus + shimmer; Chief: helmet-radio band-pass, grit and slap-back), then played.
 */
class VoiceOut(private val context: Context) {

    private var tts: TextToSpeech? = null
    @Volatile private var engineOk = false
    private val lock = Mutex()
    @Volatile private var current: AudioTrack? = null
    @Volatile private var stopRequested = false

    private suspend fun engine(): TextToSpeech? {
        tts?.let { if (engineOk) return it }
        val d = CompletableDeferred<Boolean>()
        // Google's engine has far more natural voices than some phone makers' default engines.
        val google = runCatching { context.packageManager.getPackageInfo(GOOGLE_TTS, 0); true }.getOrDefault(false)
        val t = withContext(Dispatchers.Main) {
            if (google) TextToSpeech(context, { status -> d.complete(status == TextToSpeech.SUCCESS) }, GOOGLE_TTS)
            else TextToSpeech(context) { status -> d.complete(status == TextToSpeech.SUCCESS) }
        }
        tts = t
        val ok = withTimeoutOrNull(8000) { d.await() } ?: false
        engineOk = ok
        return if (ok) t else null
    }

    /** English voices installed on the phone, best quality first. */
    suspend fun voices(): List<Voice> {
        val t = engine() ?: return emptyList()
        return runCatching { t.voices.orEmpty() }.getOrDefault(emptySet())
            .filter { it.locale.language == "en" && !it.features.orEmpty().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) }
            .sortedWith(compareBy<Voice>({ it.isNetworkConnectionRequired }, { -it.quality }, { it.name }))
    }

    fun stop() {
        stopRequested = true
        current?.let { runCatching { it.stop() } }
        tts?.stop()
    }

    @Volatile private var hushes = 0

    /** Like [stop], and what is still waiting for its turn to be spoken is dropped too. */
    fun hush() { hushes++; stop() }

    /** How many pieces of speech have started playing, so a caller can tell whether anything was said. */
    @Volatile var played = 0
        private set

    /** Which engine spoke last ("natural" or "phone"), for the Voice panel. */
    @Volatile var lastEngine: String = ""
        private set

    /**
     * Speaks [text] as [persona] and returns when playback has finished. The reply is split into short
     * pieces; the next piece is prepared while the current one plays, so there are no gaps and the
     * first words start quickly.
     */
    suspend fun speak(persona: Persona, text: String, settings: VoiceSettings) {
        val before = hushes
        lock.withLock {
            if (hushes != before) return
            stopRequested = false
            if (hushes != before) return
            Talking.standard(persona)
            try { say(persona, text, settings) } finally { Talking.standard(null) }
        }
    }

    private suspend fun say(persona: Persona, text: String, settings: VoiceSettings) {
        val clean = cleanForSpeech(text)
        if (clean.isBlank()) return
        val key = runCatching { com.masterchief.v2.SpartanApp.instance.settings.current().geminiKey }.getOrDefault("")
        var natural = settings.engine == "natural" && NeuralVoice.available(key) && !com.masterchief.v2.local.Offline.noInternet(context)
        val pieces = if (natural) pieces(clean, 170, 420) else pieces(clean, 0, 240)
        if (pieces.isEmpty()) return
        var phoneReady = false
        suspend fun phone(piece: String): Pcm? {
            val t = engine() ?: return null
            val voiceName = if (persona == Persona.CORTANA) settings.cortanaVoice else settings.chiefVoice
            val (pitch, rate) = prosody(piece, settings, persona)
            withContext(Dispatchers.Main) {
                if (!phoneReady) { t.language = Locale.US; pickVoice(t, voiceName, persona)?.let { t.voice = it }; phoneReady = true }
                t.setPitch(pitch); t.setSpeechRate(rate)
            }
            val file = synthesize(t, piece) ?: return null
            return withContext(Dispatchers.Default) { readWav(file) }.also { file.delete() }
        }
        suspend fun render(piece: String): Pcm? {
            val raw = if (natural) {
                val voice = if (persona == Persona.CORTANA) settings.cortanaNeural else settings.chiefNeural
                NeuralVoice.synth(context, key, persona, voice, piece)?.let { (s, r) -> Pcm(s, r) }
                    ?: run { natural = false; phone(piece) } // offline or limit reached: carry on with the phone voice
            } else phone(piece)
            raw ?: return null
            lastEngine = if (natural) "natural" else "phone"
            val level = if (!settings.effects) 0 else settings.fxLevel
            return withContext(Dispatchers.Default) {
                val trimmed = trimSilence(raw.samples, raw.rate)
                Pcm(fx(persona, trimmed, raw.rate, level), raw.rate)
            }
        }
        coroutineScope {
            var next: Deferred<Pcm?>? = async { render(pieces.first()) }
            for (i in pieces.indices) {
                if (stopRequested) break
                val cur = next?.await()
                next = if (i + 1 < pieces.size && !stopRequested) async { render(pieces[i + 1]) } else null
                if (cur == null) continue
                play(cur.samples, cur.rate, pauseMs = if (i + 1 < pieces.size) pauseAfter(pieces[i]) else 0)
            }
            next?.cancel()
        }
    }

    /** Natural pitch and pace movement between sentences, so the voice isn't a flat line. */
    private fun prosody(piece: String, s: VoiceSettings, p: Persona): Pair<Float, Float> {
        val basePitch = if (p == Persona.CORTANA) s.cortanaPitch else s.chiefPitch
        val baseRate = if (p == Persona.CORTANA) s.cortanaRate else s.chiefRate
        val t = piece.trim()
        var dp = (Math.floorMod(t.hashCode(), 7) - 3) * 0.006f   // small, stable variation per sentence
        var dr = (Math.floorMod(t.hashCode() / 7, 5) - 2) * 0.008f
        when {
            t.endsWith("!") -> { dp += 0.04f; dr += 0.04f }
            t.endsWith("?") -> { dp += 0.03f }
            t.length > 160 -> dr += 0.03f            // long sentences flow a little faster
            t.length < 40 -> { dr -= 0.04f }         // short ones land a bit slower
        }
        if (Regex("^(sorry|unfortunately|i'm afraid|careful|warning)", RegexOption.IGNORE_CASE).containsMatchIn(t)) { dp -= 0.03f; dr -= 0.04f }
        return (basePitch * (1 + dp)).coerceIn(0.5f, 2f) to (baseRate * (1 + dr)).coerceIn(0.5f, 2f)
    }

    /** A breath between sentences: longer after a full stop than after a comma-length piece. */
    private fun pauseAfter(piece: String): Int = when (piece.trim().lastOrNull()) {
        '.', '!', '?' -> 170
        ':', ';' -> 140
        else -> 60
    }

    private fun trimSilence(x: FloatArray, rate: Int): FloatArray {
        val thr = 0.008f
        var a = 0
        while (a < x.size && kotlin.math.abs(x[a]) < thr) a++
        var b = x.size - 1
        while (b > a && kotlin.math.abs(x[b]) < thr) b--
        val pad = (rate * 0.03).toInt()
        val from = (a - pad).coerceAtLeast(0)
        val to = (b + pad).coerceAtMost(x.size - 1)
        return if (to <= from) x else x.copyOfRange(from, to + 1)
    }

    private fun pickVoice(t: TextToSpeech, name: String, persona: Persona): Voice? {
        val all = runCatching { t.voices.orEmpty() }.getOrDefault(emptySet())
            .filter { it.locale.language == "en" && !it.features.orEmpty().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) }
        if (name.isNotBlank()) all.firstOrNull { it.name == name }?.let { return it }
        // Automatic choice: well-known natural Google voices. The online ("network") versions are the
        // most natural; they fall back to the offline copy by themselves when there's no connection.
        val preferred = if (persona == Persona.CORTANA)
            listOf("en-us-x-tpf", "en-us-x-sfg", "en-us-x-iob", "en-gb-x-gba", "en-us-x-tpc")
        else
            listOf("en-us-x-tpd", "en-us-x-iom", "en-us-x-iol", "en-gb-x-rjs", "en-gb-x-gbd")
        for (p in preferred) {
            all.filter { it.name.startsWith(p) }.maxByOrNull { (if (it.name.contains("network")) 1 else 0) * 1000 + it.quality }?.let { return it }
        }
        return all.maxByOrNull { it.quality }
    }

    private suspend fun synthesize(t: TextToSpeech, text: String): File? {
        val id = UUID.randomUUID().toString()
        val file = File(context.cacheDir, "tts_$id.wav")
        val done = CompletableDeferred<Boolean>()
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { if (utteranceId == id) done.complete(true) }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { if (utteranceId == id) done.complete(false) }
            override fun onError(utteranceId: String?, errorCode: Int) { if (utteranceId == id) done.complete(false) }
        })
        val r = t.synthesizeToFile(text, Bundle(), file, id)
        if (r != TextToSpeech.SUCCESS) return null
        val ok = withTimeoutOrNull(30_000) { done.await() } ?: false
        return if (ok && file.length() > 44) file else null
    }

    private class Pcm(val samples: FloatArray, val rate: Int)

    /** Reads a 16-bit PCM WAV (finds the "fmt " and "data" chunks properly). */
    private fun readWav(file: File): Pcm? {
        val bytes = file.readBytes()
        if (bytes.size < 44) return null
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        var rate = 22050
        var channels = 1
        var bits = 16
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4, Charsets.US_ASCII)
            val size = bb.getInt(pos + 4)
            if (id == "fmt ") {
                channels = bb.getShort(pos + 10).toInt()
                rate = bb.getInt(pos + 12)
                bits = bb.getShort(pos + 22).toInt()
            } else if (id == "data") {
                if (bits != 16) return null
                val start = pos + 8
                val len = minOf(size.takeIf { it > 0 } ?: (bytes.size - start), bytes.size - start)
                val frames = len / (2 * channels)
                val out = FloatArray(frames)
                for (i in 0 until frames) {
                    out[i] = bb.getShort(start + i * 2 * channels) / 32768f
                }
                return Pcm(out, rate)
            }
            pos += 8 + size + (size and 1)
        }
        return null
    }

    private suspend fun play(samples: FloatArray, rate: Int, pauseMs: Int = 0) = withContext(Dispatchers.IO) {
        if (samples.isEmpty() || stopRequested) return@withContext
        val gap = rate * pauseMs / 1000
        val pcm = ShortArray(samples.size + gap) { if (it < samples.size) (samples[it].coerceIn(-1f, 1f) * 32767).toInt().toShort() else 0 }
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(MicRoute.usage())
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(pcm.size * 2)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        current = track
        try {
            track.write(pcm, 0, pcm.size)
            track.play()
            played++
            val durationMs = pcm.size * 1000L / rate
            val start = System.currentTimeMillis()
            while (!stopRequested && System.currentTimeMillis() - start < durationMs + 150) {
                Thread.sleep(40)
            }
        } finally {
            runCatching { track.stop() }
            track.release()
            current = null
        }
    }

    // ---------------- character effects ----------------

    /** 0 = clean voice, 1 = subtle character (default), 2 = full holographic / helmet-radio effect. */
    private fun fx(p: Persona, x: FloatArray, rate: Int, level: Int): FloatArray = when (level) {
        0 -> normalize(x.copyOf(), 0.9f)
        1 -> if (p == Persona.CORTANA) cortanaSubtle(x, rate) else chiefSubtle(x, rate)
        else -> if (p == Persona.CORTANA) cortanaFx(x, rate) else chiefFx(x, rate)
    }

    /** Cortana, subtle: a whisper of chorus and air — still clearly a natural voice. */
    private fun cortanaSubtle(x: FloatArray, rate: Int): FloatArray {
        val tail = (rate * 0.18).toInt()
        val y = FloatArray(x.size + tail)
        val base = 0.012 * rate
        val depth = 0.002 * rate
        for (i in y.indices) {
            val dry = if (i < x.size) x[i] else 0f
            val j = i - (base + depth * sin(2 * PI * 0.7 * i / rate))
            val i0 = j.toInt()
            val frac = (j - i0).toFloat()
            val wet = if (i0 in 0 until x.size - 1) x[i0] * (1 - frac) + x[i0 + 1] * frac else 0f
            y[i] = dry * 0.94f + wet * 0.14f
        }
        val e = (rate * 0.09).toInt()
        for (i in y.indices.reversed()) if (i >= e) y[i] += y[i - e] * 0.07f
        val air = Biquad.highShelf(rate, 6000.0, 2.5)
        for (i in y.indices) y[i] = air.process(y[i])
        return normalize(y, 0.9f)
    }

    /** Master Chief, subtle: a little helmet presence and weight, no radio squeeze. */
    private fun chiefSubtle(x: FloatArray, rate: Int): FloatArray {
        val hp = Biquad.highPass(rate, 85.0, 0.7)
        val low = Biquad.peak(rate, 180.0, 0.9, 2.0)
        val presence = Biquad.peak(rate, 2300.0, 1.1, 2.0)
        val y = FloatArray(x.size + (rate * 0.06).toInt())
        for (i in y.indices) {
            var v = if (i < x.size) x[i] else 0f
            v = hp.process(v); v = low.process(v); v = presence.process(v)
            y[i] = tanh(v * 1.3f) / tanh(1.3f)
        }
        val d = (rate * 0.028).toInt()
        for (i in y.indices.reversed()) if (i >= d) y[i] += y[i - d] * 0.06f
        return normalize(y, 0.9f)
    }

    /** Cortana: gentle chorus (holographic doubling), airy shimmer echo, soft brightening. */
    private fun cortanaFx(x: FloatArray, rate: Int): FloatArray {
        val tail = (rate * 0.35).toInt()
        val y = FloatArray(x.size + tail)
        val base = 0.018 * rate
        val depth = 0.004 * rate
        for (i in y.indices) {
            val dry = if (i < x.size) x[i] else 0f
            val d = base + depth * sin(2 * PI * 0.9 * i / rate)
            val j = i - d
            val i0 = j.toInt()
            val frac = (j - i0).toFloat()
            val wet = if (i0 in 0 until x.size - 1) x[i0] * (1 - frac) + x[i0 + 1] * frac else 0f
            y[i] = dry * 0.82f + wet * 0.38f
        }
        // shimmer: two short feedback echoes
        val e1 = (rate * 0.071).toInt()
        val e2 = (rate * 0.113).toInt()
        for (i in y.indices) {
            if (i >= e1) y[i] += y[i - e1] * 0.22f
            if (i >= e2) y[i] += y[i - e2] * 0.14f
        }
        // gentle high lift (first-order) for an "electronic" edge
        var prev = 0f
        for (i in y.indices) {
            val v = y[i]
            y[i] = v + (v - prev) * 0.35f
            prev = v
        }
        return normalize(y, 0.92f)
    }

    /** Master Chief: helmet-radio band-pass, light saturation, short slap-back. */
    private fun chiefFx(x: FloatArray, rate: Int): FloatArray {
        val hp = Biquad.highPass(rate, 260.0, 0.7)
        val lp = Biquad.lowPass(rate, 3600.0, 0.8)
        val mid = Biquad.peak(rate, 1400.0, 1.0, 4.0)
        val tail = (rate * 0.12).toInt()
        val y = FloatArray(x.size + tail)
        for (i in y.indices) {
            var v = if (i < x.size) x[i] else 0f
            v = hp.process(v); v = mid.process(v); v = lp.process(v)
            y[i] = tanh(v * 2.2f) / tanh(2.2f)
        }
        val d = (rate * 0.045).toInt()
        for (i in y.indices.reversed()) if (i >= d) y[i] += y[i - d] * 0.18f
        return normalize(y, 0.9f)
    }

    private fun normalize(y: FloatArray, target: Float): FloatArray {
        var peak = 1e-6f
        for (v in y) if (kotlin.math.abs(v) > peak) peak = kotlin.math.abs(v)
        val g = target / peak
        for (i in y.indices) y[i] *= g
        return y
    }

    private class Biquad(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double) {
        var x1 = 0.0; var x2 = 0.0; var y1 = 0.0; var y2 = 0.0
        fun process(xf: Float): Float {
            val x = xf.toDouble()
            val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1; x1 = x; y2 = y1; y1 = y
            return y.toFloat()
        }
        companion object {
            private fun make(b0: Double, b1: Double, b2: Double, a0: Double, a1: Double, a2: Double) =
                Biquad(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
            fun lowPass(rate: Int, f: Double, q: Double): Biquad {
                val w = 2 * PI * f / rate; val a = sin(w) / (2 * q); val c = kotlin.math.cos(w)
                return make((1 - c) / 2, 1 - c, (1 - c) / 2, 1 + a, -2 * c, 1 - a)
            }
            fun highPass(rate: Int, f: Double, q: Double): Biquad {
                val w = 2 * PI * f / rate; val a = sin(w) / (2 * q); val c = kotlin.math.cos(w)
                return make((1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + a, -2 * c, 1 - a)
            }
            fun highShelf(rate: Int, f: Double, gainDb: Double): Biquad {
                val A = Math.pow(10.0, gainDb / 40); val w = 2 * PI * f / rate; val c = kotlin.math.cos(w)
                val a = sin(w) / 2 * Math.sqrt(2.0); val sq = 2 * Math.sqrt(A) * a
                return make(
                    A * ((A + 1) + (A - 1) * c + sq), -2 * A * ((A - 1) + (A + 1) * c), A * ((A + 1) + (A - 1) * c - sq),
                    (A + 1) - (A - 1) * c + sq, 2 * ((A - 1) - (A + 1) * c), (A + 1) - (A - 1) * c - sq,
                )
            }
            fun peak(rate: Int, f: Double, q: Double, gainDb: Double): Biquad {
                val A = Math.pow(10.0, gainDb / 40); val w = 2 * PI * f / rate
                val a = sin(w) / (2 * q); val c = kotlin.math.cos(w)
                return make(1 + a * A, -2 * c, 1 - a * A, 1 + a / A, -2 * c, 1 - a / A)
            }
        }
    }

    companion object {
        /** Removes markdown and symbols so the voice reads naturally. */
        fun cleanForSpeech(text: String): String = text
            .replace(Regex("```[\\s\\S]*?```"), " ")
            .replace(Regex("[*_#`>|~]"), "")
            .replace(Regex("\\[(.*?)]\\((.*?)\\)"), "$1")
            .replace(Regex("https?://\\S+"), "link")
            .replace(Regex("\\s+"), " ")
            .trim()

        /**
         * Splits speech into sentence-sized pieces. The first piece is kept short ([first] chars) so speaking
         * starts quickly; later ones are grouped up to [max] chars. first = 0 means one sentence per piece.
         */
        fun pieces(text: String, first: Int, max: Int): List<String> {
            val sentences = text.split(Regex("(?<=[.!?…])\\s+")).flatMap { s ->
                if (s.length <= max) listOf(s) else s.split(Regex("(?<=[,;:])\\s+")).fold(mutableListOf<String>()) { acc, part ->
                    if (acc.isNotEmpty() && acc.last().length + part.length < max) acc[acc.size - 1] = acc.last() + " " + part else acc += part
                    acc
                }
            }.filter { it.isNotBlank() }
            if (first == 0) return sentences
            val out = mutableListOf<String>()
            val sb = StringBuilder()
            for (s in sentences) {
                val limit = if (out.isEmpty()) first else max
                if (sb.isNotEmpty() && sb.length + s.length > limit) { out += sb.toString().trim(); sb.clear() }
                sb.append(s).append(' ')
            }
            if (sb.isNotBlank()) out += sb.toString().trim()
            return out
        }

        const val GOOGLE_TTS = "com.google.android.tts"

        fun chunks(text: String, max: Int): List<String> {
            val sentences = text.split(Regex("(?<=[.!?])\\s+"))
            val out = mutableListOf<String>()
            val sb = StringBuilder()
            for (s in sentences) {
                if (sb.length + s.length > max && sb.isNotEmpty()) { out += sb.toString(); sb.clear() }
                sb.append(s).append(' ')
            }
            if (sb.isNotBlank()) out += sb.toString().trim()
            return out
        }
    }
}
