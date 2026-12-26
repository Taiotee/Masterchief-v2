package com.masterchief.v2.local

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.Normalizer
import java.util.stream.IntStream
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Spartan's own small AI: it turns a sentence into its meaning (the all-MiniLM-L6-v2 model, 22 million values, Apache 2.0
 * licence) and picks the command that means the same. It writes no text and makes nothing up: it can only choose from its list.
 * Plain Kotlin, so BrainTest runs exactly what the phone runs. [data]: the file brain/brain-1.bin.
 */
internal class BrainNet(private val data: ByteArray) {
    /** Whole-number weights ([rows] × [cols]) inside [data], with one scale per row. */
    private class Table(val rows: Int, val cols: Int, val scale: FloatArray, val at: Int)
    private class Dense(val w: Table, val bias: FloatArray)
    private class Norm(val w: FloatArray, val b: FloatArray)
    private class Layer(val q: Dense, val k: Dense, val v: Dense, val out: Dense, val up: Dense, val down: Dense, val n1: Norm, val n2: Norm)

    private val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
    private val vocab: Map<String, Int>
    private val words: Table
    private val places: FloatArray
    private val first: Norm
    private val layers: List<Layer>
    val commands: List<String>
    private val head: FloatArray
    private val headBias: FloatArray

    init {
        require(data.size > 1000 && String(data, 0, 4) == "SPB1") { "Not a Spartan AI file" }
        buf.position(4)
        vocab = text().split('\n').withIndex().associate { (i, w) -> w to i }
        words = table(); places = floats(); first = Norm(floats(), floats())
        layers = List(LAYERS) {
            val d = List(6) { Dense(table(), floats()) }
            Layer(d[0], d[1], d[2], d[3], d[4], d[5], Norm(floats(), floats()), Norm(floats(), floats()))
        }
        commands = text().split('\n'); head = floats(); headBias = floats()
        require(!buf.hasRemaining() && head.size == commands.size * SIZE) { "The Spartan AI file is damaged" }
    }

    private fun text(): String { val n = buf.int; return String(data, buf.position(), n, Charsets.UTF_8).also { buf.position(buf.position() + n) } }
    private fun floats(n: Int = buf.int) = FloatArray(n) { buf.float }
    private fun table(): Table { val r = buf.int; val c = buf.int; return Table(r, c, floats(r), buf.position()).also { buf.position(it.at + r * c) } }

    // ---------------------------------------------------------------- words to numbers

    private fun pieces(t: String): IntArray {
        val out = ArrayList<Int>(32)
        val plain = Normalizer.normalize(t.lowercase(), Normalizer.Form.NFD).replace(MARKS, "")
        for (m in WORD.findAll(plain)) {
            val w = m.value
            val start = out.size
            var i = 0
            while (i < w.length) {
                var j = w.length
                var id: Int? = null
                while (j > i) { id = vocab[(if (i > 0) "##" else "") + w.substring(i, j)]; if (id != null) break; j-- }
                if (id == null) { while (out.size > start) out.removeAt(out.size - 1); out += vocab.getValue("[UNK]"); break }
                out += id; i = j
            }
        }
        return (listOf(vocab.getValue("[CLS]")) + out.take(LONGEST - 2) + vocab.getValue("[SEP]")).toIntArray()
    }

    // ---------------------------------------------------------------- the network

    private fun norm(x: FloatArray, n: Norm) {
        for (r in 0 until x.size / SIZE) {
            val o = r * SIZE
            var m = 0f; for (i in 0 until SIZE) m += x[o + i]
            m /= SIZE
            var s = 0f; for (i in 0 until SIZE) { val d = x[o + i] - m; s += d * d }
            val k = 1f / sqrt(s / SIZE + 1e-12f)
            for (i in 0 until SIZE) x[o + i] = (x[o + i] - m) * k * n.w[i] + n.b[i]
        }
    }

    private fun dense(x: FloatArray, d: Dense): FloatArray {
        val w = d.w; val n = x.size / w.cols
        val out = FloatArray(n * w.rows)
        IntStream.range(0, n).parallel().forEach { r ->
            val o = r * w.cols
            for (y in 0 until w.rows) {
                val p = w.at + y * w.cols
                var a = 0f; var b = 0f; var c = 0f; var e = 0f
                var i = 0
                while (i < w.cols) {   // every width here is a multiple of four
                    a += x[o + i] * data[p + i]; b += x[o + i + 1] * data[p + i + 1]
                    c += x[o + i + 2] * data[p + i + 2]; e += x[o + i + 3] * data[p + i + 3]
                    i += 4
                }
                out[r * w.rows + y] = (a + b + c + e) * w.scale[y] + d.bias[y]
            }
        }
        return out
    }

    private fun gelu(v: Float): Float {
        val z = abs(v) / 1.4142135f
        val t = 1f / (1f + 0.3275911f * z)
        val erf = 1f - ((((1.061405429f * t - 1.453152027f) * t + 1.421413741f) * t - 0.284496736f) * t + 0.254829592f) * t * exp(-z * z)
        return v * 0.5f * (1f + if (v < 0) -erf else erf)
    }

    private fun attend(x: FloatArray, l: Layer): FloatArray {
        val n = x.size / SIZE
        val q = dense(x, l.q); val k = dense(x, l.k); val v = dense(x, l.v)
        val out = FloatArray(x.size)
        val part = SIZE / HEADS; val shrink = 1f / sqrt(part.toFloat())
        val s = FloatArray(n)
        for (h in 0 until HEADS) for (r in 0 until n) {
            var top = -Float.MAX_VALUE
            for (c in 0 until n) {
                var a = 0f
                for (i in h * part until (h + 1) * part) a += q[r * SIZE + i] * k[c * SIZE + i]
                s[c] = a * shrink; if (s[c] > top) top = s[c]
            }
            var sum = 0f
            for (c in 0 until n) { s[c] = exp(s[c] - top); sum += s[c] }
            for (c in 0 until n) { val a = s[c] / sum; for (i in h * part until (h + 1) * part) out[r * SIZE + i] += a * v[c * SIZE + i] }
        }
        return dense(out, l.out)
    }

    /** The meaning of [t] as [SIZE] numbers. */
    fun meaning(t: String): FloatArray {
        val ids = pieces(t)
        val x = FloatArray(ids.size * SIZE)
        for ((r, id) in ids.withIndex()) for (i in 0 until SIZE) x[r * SIZE + i] = data[words.at + id * SIZE + i] * words.scale[id] + places[r * SIZE + i]
        norm(x, first)
        for (l in layers) {
            attend(x, l).let { a -> for (i in x.indices) x[i] += a[i] }
            norm(x, l.n1)
            val up = dense(x, l.up); for (i in up.indices) up[i] = gelu(up[i])
            dense(up, l.down).let { a -> for (i in x.indices) x[i] += a[i] }
            norm(x, l.n2)
        }
        val m = FloatArray(SIZE)
        for (i in x.indices) m[i % SIZE] += x[i]
        var s = 0f; for (a in m) s += a * a
        s = 1f / sqrt(s); for (i in m.indices) m[i] *= s
        return m
    }

    /** The command that fits [t] best ("none" when it isn't one), and how sure that is, 0 to 1. */
    fun choose(t: String): Pair<String, Float> {
        val m = meaning(t)
        val s = FloatArray(commands.size) { c -> var a = headBias[c]; for (i in 0 until SIZE) a += head[c * SIZE + i] * m[i]; a }
        val top = s.max()
        var sum = 0f; for (i in s.indices) { s[i] = exp(s[i] - top); sum += s[i] }
        val best = s.indices.maxBy { s[it] }
        return commands[best] to s[best] / sum
    }

    private companion object {
        const val SIZE = 384
        const val HEADS = 12
        const val LAYERS = 6
        const val LONGEST = 64
        val MARKS = Regex("\\p{Mn}+")
        val WORD = Regex("[\\p{L}\\p{N}]+|[^\\s\\p{L}\\p{N}]")
    }
}
