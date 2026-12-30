package com.masterchief.v2.voice

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Is it still the user talking, once a conversation is open? The rules and the sound processing, without Android code,
 * so VoiceRulesTest checks them on every build. The engine itself is in [VoiceId].
 *
 * Measured on 40 speakers (clean, and in a noisy room): with 1.5 s of speech the user scores 0.42 or more 95 times in
 * 100, and other people 0.37 or less 99 times in 100. Under a second the two overlap more.
 */
object VoiceRules {
    const val RATE = 16000

    /** YOU: may approve things. MAYBE: may talk and ask, not approve. OTHER: ignored. */
    enum class Who { YOU, MAYBE, OTHER }

    /** Long enough to recognise the user by, and accepted as an approval (checked by VoiceRulesTest). */
    const val SURE_SEND = "Yes, please go ahead and send that message now."

    const val RECENT_MS = 60_000L

    /** [strict]: 0 relaxed … 1 strict. [seconds]: how much speech there was. [knownAgo]: since the user was last recognised for certain. */
    fun judge(score: Float, seconds: Float, strict: Float, knownAgo: Long?): Who {
        val shift = (strict.coerceIn(0f, 1f) - 0.5f) * 0.10f
        return when {
            score >= 0.42f + shift -> Who.YOU
            score >= 0.34f + shift -> Who.MAYBE
            // "yes", "the second one": too short to be sure of, but likely the person who was just talking
            seconds < 1.0f && knownAgo != null && knownAgo < RECENT_MS && score >= 0.23f + shift -> Who.MAYBE
            else -> Who.OTHER
        }
    }

    /**
     * The score for a voice that came through earbuds: they sound duller than the phone's mic, and basic Bluetooth drops everything above 4 kHz.
     * [phone]: against the recording made with the phone. [own]: against one made through these earbuds, if there is one; [alike] says how much the
     * two recordings have in common. Everyone sounds more alike through the same earbuds, so [own] alone would let others in. The numbers are from
     * the same 40 speakers through simulated earbuds: others get through about as often as with the phone's mic.
     */
    fun viaEarbuds(phone: Float, own: Float?, alike: Float, narrow: Boolean): Float =
        if (own == null) phone + (if (narrow) 0.07f else 0.02f) else (phone + own) / 2 - 0.17f * (1 - alike)

    /** Basic Bluetooth: hardly anything above 4 kHz. */
    fun narrow(pcm: ShortArray): Boolean {
        var low = 0.0; var high = 0.0
        val re = DoubleArray(NFFT); val im = DoubleArray(NFFT)
        var p = 0
        while (p + NFFT <= pcm.size) {
            var avg = 0.0
            for (i in 0 until NFFT) avg += pcm[p + i]
            avg /= NFFT
            for (i in 0 until NFFT) { re[i] = (pcm[p + i] - avg) / 32768.0 * (0.5 - 0.5 * cos(2 * PI * i / (NFFT - 1))); im[i] = 0.0 }
            fft(re, im)
            for (k in 10 until 109) low += re[k] * re[k] + im[k] * im[k]
            for (k in 138 until 240) high += re[k] * re[k] + im[k] * im[k]
            p += 800
        }
        return low > 0 && high < low * 2e-5
    }

    /**
     * What was said while the earbuds were connecting: where to start in it, or null if nothing was. [levels]: how loud, per 50 ms. The end of
     * the wake word itself, right at the start, doesn't count.
     */
    fun saidMeanwhile(levels: List<Float>): Int? {
        if (levels.isEmpty()) return null
        val thr = (levels.sorted()[levels.size / 10] * 2.5f).coerceIn(0.006f, 0.03f)
        val loud = levels.map { it > thr }
        var from = 0
        if (loud.take(2).any { it }) {
            var last = loud.indexOfFirst { it }
            for (i in last until loud.size) { if (loud[i]) last = i else if (i - last >= 4) break }
            if (last <= 8 && last + 4 < loud.size) from = last + 1
        }
        val rest = loud.drop(from)
        return if (rest.count { it } < 6) null else maxOf(from, from + rest.indexOf(true) - 4)
    }

    /** Clearly somebody else, in the middle of what was the user's turn. */
    fun left(score: Float) = score < 0.20f

    /** For the user's eyes: 0.42 (enough) reads as 70%, a typical match as 85-95%. */
    fun percent(score: Float): Int = (if (score <= 0.42f) score / 0.42f * 70f else 70f + (score - 0.42f) / 0.38f * 30f).toInt().coerceIn(0, 100)

    fun unit(v: FloatArray): FloatArray { var s = 0.0; for (x in v) s += x * x; val n = sqrt(s).toFloat().coerceAtLeast(1e-9f); return FloatArray(v.size) { v[it] / n } }
    fun dot(a: FloatArray, b: FloatArray): Float { var s = 0f; for (i in 0 until minOf(a.size, b.size)) s += a[i] * b[i]; return s }
    fun mean(l: List<FloatArray>): FloatArray = unit(FloatArray(l.first().size) { i -> l.sumOf { it[i].toDouble() }.toFloat() })

    fun rms(b: ShortArray, n: Int = b.size): Float { var s = 0.0; for (i in 0 until n) { val v = b[i] / 32768.0; s += v * v }; return sqrt(s / n.coerceAtLeast(1)).toFloat() }

    // ---------------------------------------------------------------- what the engine listens to

    private const val FRAME = 400
    private const val HOP = 160
    private const val NFFT = 512
    const val BANDS = 80
    private val window = DoubleArray(FRAME) { (0.5 - 0.5 * cos(2 * PI * it / (FRAME - 1))).pow(0.85) }
    private val mel: Array<Pair<Int, FloatArray>> = run {
        fun m(f: Double) = 1127.0 * ln(1.0 + f / 700.0)
        val lo = m(20.0); val step = (m(7600.0) - lo) / (BANDS + 1)
        Array(BANDS) { b ->
            val l = lo + b * step; val c = l + step; val r = c + step
            val w = (0 until NFFT / 2).map { k -> val x = m(k * RATE.toDouble() / NFFT); if (x <= l || x >= r) 0.0 else if (x <= c) (x - l) / step else (r - x) / step }
            val a = w.indexOfFirst { it > 0 }.coerceAtLeast(0); val z = w.indexOfLast { it > 0 }
            a to FloatArray(max(0, z - a + 1)) { w[a + it].toFloat() }
        }
    }

    /** Log-mel features, [BANDS] per 10 ms, with the average of each band taken off (so the microphone's own colour matters less). */
    fun features(pcm: ShortArray): FloatArray {
        val frames = (pcm.size + HOP / 2) / HOP
        if (frames < 20) return FloatArray(0)
        val out = FloatArray(frames * BANDS)
        val x = DoubleArray(FRAME); val re = DoubleArray(NFFT); val im = DoubleArray(NFFT); val p = FloatArray(NFFT / 2)
        for (f in 0 until frames) {
            val start = f * HOP + HOP / 2 - FRAME / 2
            var avg = 0.0
            for (i in 0 until FRAME) {
                var j = start + i
                while (j < 0 || j >= pcm.size) j = if (j < 0) -j - 1 else 2 * pcm.size - 1 - j       // mirrored at the ends
                x[i] = pcm[j] / 32768.0; avg += x[i]
            }
            avg /= FRAME
            for (i in 0 until FRAME) x[i] -= avg
            re.fill(0.0); im.fill(0.0)
            for (i in 0 until FRAME) re[i] = (x[i] - 0.97 * x[max(0, i - 1)]) * window[i]
            fft(re, im)
            for (k in p.indices) p[k] = (re[k] * re[k] + im[k] * im[k]).toFloat()
            for (b in 0 until BANDS) {
                val (a, w) = mel[b]
                var s = 0f
                for (k in w.indices) s += w[k] * p[a + k]
                out[f * BANDS + b] = ln(max(s, 1.1920929e-7f))
            }
        }
        for (b in 0 until BANDS) {
            var s = 0.0
            for (f in 0 until frames) s += out[f * BANDS + b]
            val m = (s / frames).toFloat()
            for (f in 0 until frames) out[f * BANDS + b] -= m
        }
        return out
    }

    private fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { val a = re[i]; re[i] = re[j]; re[j] = a; val b = im[i]; im[i] = im[j]; im[j] = b }
        }
        var len = 2
        while (len <= n) {
            val half = len / 2
            for (k in 0 until half) {
                val wr = cos(2 * PI * k / len); val wi = -kotlin.math.sin(2 * PI * k / len)
                var i = k
                while (i < n) {
                    val a = i + half
                    val vr = re[a] * wr - im[a] * wi; val vi = re[a] * wi + im[a] * wr
                    re[a] = re[i] - vr; im[a] = im[i] - vi
                    re[i] += vr; im[i] += vi
                    i += len
                }
            }
            len = len shl 1
        }
    }

    /**
     * Only lets the user's voice through, a piece of 50 ms at a time. The start of each thing said is held back until
     * the voice is known (0.7 s of speech, or the end of something shorter) and then sent all at once, so nothing is
     * lost and nobody else's words leave the phone. It keeps checking: the TV carrying on after the user stops is cut off.
     */
    class Gate(private val strict: Float, private var knownAt: Long?, private val now: () -> Long, private val score: (ShortArray) -> Float?) {
        enum class State { QUIET, HOLD, OPEN, SHUT }

        @Volatile var state = State.QUIET; private set
        /** Who the last words let through came from. */
        @Volatile var who = Who.MAYBE; private set
        /** Set when somebody was turned away; the caller takes it to tell the user. */
        @Volatile var turnedAway: Float? = null

        private class Piece(val pcm: ShortArray, val loud: Boolean)
        private val held = ArrayList<Piece>()       // since the voice began, or the last bit of quiet
        private val recent = ArrayList<Piece>()     // the last 2 s
        private var noise = 0.002f
        private var loudRun = 0
        private var quietRun = 0
        private var voiced = 0
        private var strikes = 0

        /** [audible]: false when it can only be her own voice coming back. Returns what may be sent, oldest first; null in the list = silence. */
        fun feed(pcm: ShortArray, level: Float, audible: Boolean = true): List<ShortArray?> {
            val thr = maxOf(0.005f, noise * 3f)
            val loud = audible && level > thr
            if (audible && state == State.QUIET) noise = if (level < thr) noise * 0.95f + level * 0.05f else noise * 0.995f + level * 0.005f
            val piece = Piece(pcm.copyOf(), loud)
            recent += piece; if (recent.size > 40) recent.removeAt(0)
            if (loud) { loudRun++; quietRun = 0 } else { loudRun = 0; quietRun++ }
            when (state) {
                State.QUIET -> {
                    held += piece; if (held.size > 6) held.removeAt(0)
                    if (loudRun < 2) return listOf(null)
                    state = State.HOLD; voiced = loudRun
                    return emptyList()
                }
                State.HOLD -> {
                    held += piece
                    if (loud) voiced++
                    val over = quietRun >= 6
                    if (over && voiced < 4) { reset(); return listOf(null) }                    // a click or a bump
                    if (!over && !(loud && voiced in CHECKS)) return emptyList()
                    val s = score(join(held)) ?: return open(Who.MAYBE, held)                   // the engine failed: never lock the user out
                    val w = judge(s, (held.size - quietRun - 4) / 20f, strict, knownAt?.let { now() - it })
                    return when {
                        w == Who.YOU || (w == Who.MAYBE && (over || voiced >= CHECKS[2])) -> open(w, held)
                        over -> { turnedAway = s; reset(); listOf(null) }
                        voiced >= CHECKS.last() -> { turnedAway = s; state = State.SHUT; held.clear(); voiced = 0; listOf(null) }
                        else -> emptyList()
                    }
                }
                State.OPEN -> {
                    if (quietRun >= 16) { reset(); return listOf(pcm) }
                    if (loud && ++voiced >= 30) {
                        voiced = 0
                        val s = score(join(recent.takeLast(30))) ?: return listOf(pcm)
                        if (judge(s, 1.5f, strict, null) == Who.YOU) { knownAt = now(); who = Who.YOU; strikes = 0 }
                        else if ((left(s) || (who != Who.YOU && judge(s, 1.5f, strict, null) == Who.OTHER)) && ++strikes >= 2) { state = State.SHUT; strikes = 0; turnedAway = s; return listOf(null) }
                        else if (!left(s)) strikes = 0
                    }
                    return listOf(pcm)
                }
                State.SHUT -> {
                    if (quietRun >= 10) { reset(); return listOf(null) }
                    if (loud && ++voiced >= 16) {                                              // the user may be talking over the TV
                        voiced = 0
                        val part = recent.takeLast(32)
                        val s = score(join(part)) ?: return open(Who.MAYBE, part)
                        if (judge(s, 1.5f, strict, null) == Who.YOU) return open(Who.YOU, part)
                    }
                    return listOf(null)
                }
            }
        }

        private fun open(w: Who, part: List<Piece>): List<ShortArray?> {
            who = w; if (w == Who.YOU) knownAt = now()
            val out = part.map { it.pcm }
            state = State.OPEN; held.clear(); voiced = 0; strikes = 0; turnedAway = null
            return out
        }

        private fun reset() { state = State.QUIET; held.clear(); voiced = 0; loudRun = 0; strikes = 0 }

        private fun join(l: List<Piece>): ShortArray {
            val out = ShortArray(l.sumOf { it.pcm.size }); var o = 0
            for (p in l) { p.pcm.copyInto(out, o); o += p.pcm.size }
            return out
        }

        private companion object { val CHECKS = intArrayOf(14, 22, 32, 46) }       // 0.7, 1.1, 1.6 and 2.3 s of speech
    }
}
