package com.masterchief.v2.voice

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

/**
 * The tiny listener of the new wake word (trial): a network of 33,154 numbers, trained for this app on computer-made
 * voices, that says every 40 ms how much the last second or so sounded like "Cortana" and like "Chief". It costs a small
 * fraction of the full speech check, so it can listen all the time and call the full check only when it may matter.
 * No Android code: WakeStepsTest checks it against the original on every build.
 */
internal class TinyEar(weights: ByteArray) {
    private val b = ByteBuffer.wrap(weights).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
    private fun take(n: Int) = FloatArray(n).also { b.get(it) }

    private class Block(val gap: Int, val along: FloatArray, val across: FloatArray, val bias: FloatArray, val scale: FloatArray) {
        val past = Array((K - 1) * gap + 1) { FloatArray(C) }
        var at = 0
    }

    init { require(weights.size == SIZE * 4) { "wrong size: ${weights.size}" } }
    private val inW = take(K * MEL * C)
    private val inB = take(C)
    private val blocks = GAPS.map { Block(it, take(K * C), take(C * C), take(C), take(C)) }
    private val outW = take(C * 2)
    private val outB = take(2)

    // ---- sound → 32 bands every 10 ms
    private val window = FloatArray(WIN) { (0.5 - 0.5 * cos(2 * PI * it / (WIN - 1))).toFloat() }
    private val wCos = FloatArray(NF / 2) { cos(2 * PI * it / NF).toFloat() }
    private val wSin = FloatArray(NF / 2) { (-sin(2 * PI * it / NF)).toFloat() }
    private val flip = IntArray(NF) { Integer.reverse(it) ushr (32 - Integer.numberOfTrailingZeros(NF)) }
    private val bands: Array<Pair<Int, FloatArray>> = run {
        fun mel(f: Double) = 2595 * log10(1 + f / 700)
        fun hz(m: Double) = 700 * (10.0.pow(m / 2595) - 1)
        val lo = mel(100.0); val hi = mel(7600.0)
        val p = DoubleArray(MEL + 2) { hz(lo + (hi - lo) * it / (MEL + 1)) }
        Array(MEL) { i ->
            val w = FloatArray(NF / 2 + 1) { k -> val f = k * 16000.0 / NF; max(0.0, min((f - p[i]) / (p[i + 1] - p[i]), (p[i + 2] - f) / (p[i + 2] - p[i + 1]))).toFloat() }
            val first = w.indexOfFirst { it > 0 }.coerceAtLeast(0)
            first to w.copyOfRange(first, w.indexOfLast { it > 0 }.coerceAtLeast(first) + 1)
        }
    }
    private val re = FloatArray(NF); private val im = FloatArray(NF)

    private val tail = FloatArray(WIN + HOP)          // sound not used up yet
    private var have = 0
    private val frames = Array(K) { FloatArray(MEL) }  // the last five, oldest first from [frame]
    private var frame = 0
    private val x = FloatArray(C); private val y = FloatArray(C); private val z = FloatArray(C)

    /** Forgets everything heard. */
    fun reset() {
        have = 0; frame = 0
        frames.forEach { it.fill(0f) }
        blocks.forEach { q -> q.at = 0; q.past.forEach { it.fill(0f) } }
    }

    /** Takes in sound (16 kHz) and hands over a score for each 40 ms that is complete: for Cortana, for Chief. */
    fun feed(pcm: ShortArray, n: Int = pcm.size, score: (Float, Float) -> Unit) {
        for (i in 0 until n) {
            tail[have++] = pcm[i] / 32768f
            if (have == WIN) {
                spectrum(frames[frame % K])
                if (frame % 2 == 0) step(frame % 4 == 0, score)
                frame++
                if (frame == 4 * K * 1_000_000) frame = 0
                System.arraycopy(tail, HOP, tail, 0, WIN - HOP); have = WIN - HOP
            }
        }
    }

    private fun spectrum(out: FloatArray) {
        for (i in 0 until NF) { val j = flip[i]; re[i] = if (j < WIN) tail[j] * window[j] else 0f; im[i] = 0f }
        var len = 2
        while (len <= NF) {
            val half = len / 2; val jump = NF / len
            var s = 0
            while (s < NF) {
                var t = 0
                for (k in s until s + half) {
                    val o = k + half; val a = re[o] * wCos[t] - im[o] * wSin[t]; val c = re[o] * wSin[t] + im[o] * wCos[t]
                    re[o] = re[k] - a; im[o] = im[k] - c; re[k] += a; im[k] += c; t += jump
                }
                s += len
            }
            len *= 2
        }
        for (i in 0 until MEL) {
            val (first, w) = bands[i]; var e = 0f
            for (k in w.indices) { val r = re[first + k]; val m = im[first + k]; e += w[k] * (r * r + m * m) }
            out[i] = (ln(e + 1e-5f) + 5f) / 4f
        }
    }

    private fun step(tell: Boolean, score: (Float, Float) -> Unit) {
        inB.copyInto(x)
        for (k in 0 until K) {
            val f = frames[(frame + 1 + k) % K]
            for (m in 0 until MEL) { val v = f[m]; val o = (k * MEL + m) * C; for (c in 0 until C) x[c] += v * inW[o + c] }
        }
        for (c in 0 until C) if (x[c] < 0) x[c] = 0f
        for (q in blocks) {
            val size = q.past.size
            x.copyInto(q.past[q.at])
            y.fill(0f)
            for (j in 0 until K) {
                val p = q.past[(q.at - j * q.gap + size) % size]; val o = (K - 1 - j) * C
                for (c in 0 until C) y[c] += p[c] * q.along[o + c]
            }
            q.at = (q.at + 1) % size
            q.bias.copyInto(z)
            for (i in 0 until C) { val v = y[i]; val o = i * C; for (c in 0 until C) z[c] += v * q.across[o + c] }
            for (c in 0 until C) if (z[c] > 0) x[c] += z[c] * q.scale[c]
        }
        if (!tell) return
        var a = outB[0]; var d = outB[1]
        for (c in 0 until C) { a += x[c] * outW[2 * c]; d += x[c] * outW[2 * c + 1] }
        score(a, d)
    }

    companion object {
        private const val WIN = 400; private const val HOP = 160; private const val NF = 512
        private const val MEL = 32; private const val C = 64; private const val K = 5
        private val GAPS = intArrayOf(1, 2, 4, 6, 8).toList()
        const val SIZE = K * MEL * C + C + 5 * (K * C + C * C + C + C) + C * 2 + 2
    }
}
