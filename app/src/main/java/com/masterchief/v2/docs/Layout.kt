package com.masterchief.v2.docs

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** A table from a document. [cols]: where its columns stand on the page (left, right), when that is known. */
class Table(val name: String, val rows: List<List<String>>, val cols: List<Pair<Float, Float>> = emptyList())

/** A document as read: its text with table cells kept apart by " | ", its tables, and what the reader should know ([note]). */
class Reading(val text: String, val tables: List<Table>, val note: String = "")

/**
 * Puts a page back in rows and columns from where its words stand, so that "paid in" stays apart from "paid out".
 * For PDFs, scans and photos alike. No Android code: LayoutTest checks it on every build.
 */
object Layout {
    /** [y] grows downwards; [h] is about the size of the letters. */
    class Word(val text: String, val x0: Float, val x1: Float, val y: Float, val h: Float)

    private class Line(val words: MutableList<Word>) {
        val y get() = words[0].y
        lateinit var cells: List<List<Word>>
        val text get() = words.joinToString(" ") { it.text }
    }

    private val MONEY = Regex("\\d[.,]\\d{2}(?!\\d)")
    private val NUMBER = Regex("^[-+(£$€₦]*\\d[\\d,. ]*%?\\)?(?: ?(?:CR|DR|OD|D|C))?$", RegexOption.IGNORE_CASE)

    /** Turns a tilted photo straight: [slopes] are the angles (radians) at which its lines run. */
    fun straighten(words: List<Word>, slopes: List<Float>): List<Word> {
        if (slopes.isEmpty()) return words
        val a = slopes.sorted()[slopes.size / 2]
        if (abs(a) < 0.004f || abs(a) > 0.6f) return words
        val c = cos(-a); val s = sin(-a)
        return words.map { w ->
            val mx = (w.x0 + w.x1) / 2; val half = (w.x1 - w.x0) / 2
            val x = mx * c - w.y * s; val y = mx * s + w.y * c
            Word(w.text, x - half, x + half, y, w.h)
        }
    }

    fun slope(x0: Float, y0: Float, x1: Float, y1: Float) = atan2(y1 - y0, x1 - x0)

    /** The page's text with its tables in columns, or null if it holds no table (its ordinary reading order is better then). */
    fun page(words: List<Word>, name: String): Reading? {
        val lines = lines(words.filter { it.text.isNotBlank() })
        if (lines.size < 3) return null
        val pitch = lines.zipWithNext { a, b -> b.y - a.y }.sorted().let { it[it.size / 2] }
        val out = StringBuilder(); val tables = ArrayList<Table>()
        var i = 0
        while (i < lines.size) {
            val end = if (lines[i].cells.size >= 2) blockEnd(lines, i, pitch) else i
            val t = if (end - i >= 3) table(lines.subList(i, end), if (tables.isEmpty()) name else "$name, table ${tables.size + 1}") else null
            if (t == null) {
                // not a table from here on: this line as it is, and try again from the next
                out.append(lines[i].cells.joinToString("  ") { c -> c.joinToString(" ") { it.text } }).append('\n'); i++
            } else {
                tables += t
                t.rows.forEach { r -> out.append(line(r)).append('\n') }
                i = end
            }
        }
        return if (tables.isEmpty()) null else Reading(out.toString(), tables)
    }

    fun line(r: List<String>) = r.joinToString(" | ").trimEnd()

    private fun lines(words: List<Word>): List<Line> {
        val out = ArrayList<Line>()
        for (w in words.sortedBy { it.y }) {
            val l = out.lastOrNull()?.takeIf { abs(it.words.sumOf { q -> q.y.toDouble() } / it.words.size - w.y) < 0.45 * min(it.words[0].h, w.h).coerceAtLeast(1f) }
            if (l != null) l.words += w else out += Line(mutableListOf(w))
        }
        out.forEach { l ->
            l.words.sortBy { it.x0 }
            val cells = ArrayList<MutableList<Word>>()
            for (w in l.words) {
                val p = cells.lastOrNull()?.last()
                if (p != null && w.x0 - p.x1 < 1.15f * max(p.h, w.h)) cells.last() += w else cells += mutableListOf(w)
            }
            l.cells = cells
        }
        return out
    }

    /** Where the run of rows that starts at [from] stops: at a wide gap, or after a few lines without columns. */
    private fun blockEnd(lines: List<Line>, from: Int, pitch: Float): Int {
        var end = from + 1; var plain = 0; var i = from + 1
        while (i < lines.size) {
            if (lines[i].y - lines[i - 1].y > max(3.2f * pitch, 3.2f * lines[i].words[0].h)) break
            if (lines[i].cells.size >= 2) { plain = 0; end = i + 1 } else if (++plain > 3) break
            i++
        }
        // a last line without columns that belongs to the row above it
        while (end < lines.size && end - from >= 3 && lines[end].cells.size == 1 && lines[end].y - lines[end - 1].y < 1.6f * pitch && lines[end].text.length < 60 && plain <= 2 && !lines[end].text.endsWith(".")) end++
        return end
    }

    private fun table(block: List<Line>, name: String): Table? {
        val many = block.filter { it.cells.size >= 2 }
        if (many.size < 3) return null
        // rows with sums show best where the columns are: headings and summary boxes don't keep to them
        val guide = many.filter { MONEY.containsMatchIn(it.text) }.takeIf { it.size >= 3 }
            ?: many.filter { l -> l.text.any { it.isDigit() } }.takeIf { it.size >= 3 && it.size * 2 > many.size } ?: many
        val h = guide.map { it.words[0].h }.sorted().let { it[it.size / 2] }.coerceAtLeast(1f)
        val left = guide.minOf { it.words.first().x0 }; val unit = h / 10
        val size = ((guide.maxOf { l -> l.words.maxOf { it.x1 } } - left) / unit).toInt() + 2
        if (size > 20_000) return null
        val cover = IntArray(size)
        for (l in guide) {
            val on = BooleanArray(size)
            l.words.forEach { w -> for (k in ((w.x0 - left) / unit).toInt()..((w.x1 - left) / unit).toInt()) if (k in 0 until size) on[k] = true }
            for (k in 0 until size) if (on[k]) cover[k]++
        }
        val stray = if (guide.size >= 60) guide.size / 40 else if (guide.size >= 12) 1 else 0
        val gap = if (guide.size >= 12) 5 else 10
        val cols = ArrayList<FloatArray>()
        var k = 0
        while (k < size) {
            if (cover[k] <= stray) { k++; continue }
            val s = k; while (k < size && cover[k] > stray) k++
            val a = left + s * unit; val b = left + k * unit
            if (cols.isNotEmpty() && a - cols.last()[1] < gap * unit) cols.last()[1] = b else cols += floatArrayOf(a, b)
        }
        // a heading or a sum that stands on its own between the columns is a column too (a page with no money paid in)
        for (l in many) for (c in l.cells) {
            val a = c.first().x0; val b = c.last().x1; val t = c.joinToString(" ") { it.text }
            if (cols.any { a < it[1] && b > it[0] }) continue
            if (NUMBER.matches(t) || (l.cells.size >= 3 && t.length <= 24 && !t.any { it.isDigit() })) { cols += floatArrayOf(a, b); cols.sortBy { it[0] } }
        }
        if (cols.size < 2 || cols.size > 30) return null
        // each cell goes to its column; a cell that runs over several is cut where a word starts in the next one
        val rows = block.map { l ->
            val r = Array(cols.size) { StringBuilder() }
            for (c in l.cells) {
                val a = c.first().x0; val b = c.last().x1
                val over = cols.indices.filter { a < cols[it][1] && b > cols[it][0] }
                if (over.size <= 1) { put(r[over.firstOrNull() ?: nearest(cols, a, b)], c.joinToString(" ") { it.text }); continue }
                for (w in c) put(r[cols.indices.maxByOrNull { min(w.x1, cols[it][1]) - max(w.x0, cols[it][0]) }!!], w.text)
            }
            r.map { it.toString() }
        }
        // two columns of running text (a leaflet, an article) are not a table
        val filled = cols.indices.map { i -> rows.map { it[i] }.filter { it.isNotBlank() } }
        val numbers = filled.count { f -> f.size >= 2 && f.count { NUMBER.matches(it) } * 2 >= f.size }
        if (numbers == 0 && filled.any { f -> f.isEmpty() || f.sumOf { it.length } / f.size > 26 }) return null
        return Table(name, rows, cols.map { it[0] to it[1] })
    }

    private fun put(b: StringBuilder, t: String) { if (b.isNotEmpty()) b.append(' '); b.append(t) }
    private fun nearest(cols: List<FloatArray>, a: Float, b: Float) = cols.indices.minByOrNull { max(cols[it][0] - b, a - cols[it][1]) }!!
}
