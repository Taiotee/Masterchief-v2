package com.masterchief.v2.docs

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.File
import java.io.InputStream
import java.io.StringReader
import java.math.BigDecimal
import java.math.RoundingMode
import java.nio.charset.Charset
import java.time.LocalDateTime
import java.util.zip.ZipFile
import javax.xml.parsers.SAXParserFactory

/** Spreadsheets, Word, PowerPoint, OpenDocument and CSV files, with their tables kept as tables. No Android code: OfficeTest checks it. */
object Office {
    private const val MAX_ROWS = 60_000
    private const val MAX_COLS = 200

    private abstract class Xml : DefaultHandler() {
        override fun resolveEntity(publicId: String?, systemId: String?) = InputSource(StringReader(""))
        fun name(local: String?, q: String) = (if (local.isNullOrEmpty()) q else local).substringAfter(':')
        override fun startElement(uri: String?, local: String?, q: String, a: Attributes) = open(name(local, q), a)
        override fun endElement(uri: String?, local: String?, q: String) = close(name(local, q))
        open fun open(n: String, a: Attributes) {}
        open fun close(n: String) {}
        fun Attributes.get(n: String): String? = (0 until length).firstOrNull { getQName(it).substringAfter(':') == n || getLocalName(it) == n }?.let { getValue(it) }
    }
    private object Enough : RuntimeException() { private fun readResolve(): Any = Enough }

    private fun parse(s: InputStream, h: Xml) {
        try { SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser().parse(s, h) } catch (_: Enough) {}
    }
    private fun ZipFile.each(n: String, h: Xml) { getEntry(n)?.let { e -> getInputStream(e).use { parse(it, h) } } }

    // ---------------------------------------------------------------- Excel

    fun xlsx(f: File): Reading = ZipFile(f).use { z ->
        val words = ArrayList<String>()
        z.each("xl/sharedStrings.xml", object : Xml() {
            val b = StringBuilder(); var on = false; var sound = false
            override fun open(n: String, a: Attributes) { when (n) { "si" -> b.clear(); "rPh" -> sound = true; "t" -> on = !sound } }
            override fun characters(c: CharArray, s: Int, l: Int) { if (on) b.append(c, s, l) }
            override fun close(n: String) { when (n) { "t" -> on = false; "rPh" -> sound = false; "si" -> words += b.toString() } }
        })
        // which cell styles are dates or percentages
        val codes = HashMap<Int, String>(); val styles = ArrayList<Char>()
        z.each("xl/styles.xml", object : Xml() {
            var cells = false
            override fun open(n: String, a: Attributes) {
                when (n) {
                    "numFmt" -> codes[a.get("numFmtId")?.toIntOrNull() ?: -1] = a.get("formatCode").orEmpty()
                    "cellXfs" -> cells = true
                    "xf" -> if (cells) styles += look(a.get("numFmtId")?.toIntOrNull() ?: 0, codes)
                }
            }
            override fun close(n: String) { if (n == "cellXfs") cells = false }
        })
        val sheets = ArrayList<Triple<String, String, Boolean>>(); var since1904 = false; val files = HashMap<String, String>()
        z.each("xl/workbook.xml", object : Xml() {
            override fun open(n: String, a: Attributes) {
                if (n == "workbookPr") since1904 = a.get("date1904") in setOf("1", "true")
                if (n == "sheet") sheets += Triple(a.get("name").orEmpty(), a.getValue("r:id") ?: a.get("id").orEmpty(), a.get("state") in setOf("hidden", "veryHidden"))
            }
        })
        z.each("xl/_rels/workbook.xml.rels", object : Xml() {
            override fun open(n: String, a: Attributes) { if (n == "Relationship") files[a.get("Id").orEmpty()] = a.get("Target").orEmpty() }
        })
        val found = sheets.mapNotNull { (n, id, hidden) -> files[id]?.let { t -> Triple(n, if (t.startsWith("/")) t.drop(1) else "xl/$t", hidden) } }
            .ifEmpty { z.entries().toList().map { it.name }.filter { it.startsWith("xl/worksheets/sheet") }.sortedWith(compareBy({ it.length }, { it })).mapIndexed { i, n -> Triple("Sheet${i + 1}", n, false) } }
        val tables = ArrayList<Table>(); var left = MAX_ROWS; var cut = false
        for ((title, path, hidden) in found) {
            val rows = ArrayList<List<String>>()
            z.each(path, object : Xml() {
                var row = ArrayList<String>(); var col = 0; var type = ""; var style = 0; val b = StringBuilder(); var on = false
                override fun open(n: String, a: Attributes) {
                    when (n) {
                        "row" -> { row = ArrayList(); col = 0 }
                        "c" -> { a.get("r")?.let { col = column(it) }; type = a.get("t").orEmpty(); style = a.get("s")?.toIntOrNull() ?: 0; b.clear() }
                        "v", "t" -> on = true
                    }
                }
                override fun characters(c: CharArray, s: Int, l: Int) { if (on) b.append(c, s, l) }
                override fun close(n: String) {
                    when (n) {
                        "v", "t" -> on = false
                        "c" -> {
                            val raw = b.toString()
                            val v = when (type) {
                                "s" -> words.getOrElse(raw.trim().toIntOrNull() ?: -1) { "" }
                                "b" -> if (raw == "1") "yes" else "no"
                                "str", "inlineStr", "e", "d" -> raw
                                else -> number(raw, styles.getOrElse(style) { 'n' }, since1904)
                            }
                            if (v.isNotBlank() && col < MAX_COLS) { while (row.size < col) row += ""; if (row.size == col) row += clean(v) }
                            col++
                        }
                        "row" -> if (row.isNotEmpty()) { rows += row; if (--left <= 0) { cut = true; throw Enough } }
                    }
                }
            })
            if (rows.isNotEmpty()) tables += Table(title + (if (hidden) " (hidden sheet)" else ""), rows)
            if (cut) break
        }
        Reading(tables.joinToString("\n\n") { text(it) }, tables, if (cut) "Only the first $MAX_ROWS rows were read." else "")
    }

    private fun column(ref: String): Int { var n = 0; for (c in ref) { if (!c.isLetter()) break; n = n * 26 + (c.uppercaseChar() - 'A' + 1) }; return n - 1 }

    private fun look(id: Int, codes: Map<Int, String>): Char {
        val c = codes[id]?.replace(Regex("\"[^\"]*\"|\\[[^\\]]*\\]|\\\\."), "")?.lowercase()
        return when {
            id in 14..22 || id in 45..47 -> 'd'
            c == null -> if (id == 9 || id == 10) '%' else 'n'
            '%' in c -> '%'
            c != "general" && c.any { it in "dy" } || Regex("m{3,}|h+:|:s").containsMatchIn(c) -> 'd'
            else -> 'n'
        }
    }

    private fun number(raw: String, kind: Char, since1904: Boolean): String {
        val d = raw.trim().toDoubleOrNull() ?: return raw
        if (kind == 'd' && d in 1.0..2_900_000.0) {
            val minutes = Math.round(d * 1440)
            val t = LocalDateTime.of(1899, 12, 30, 0, 0).plusDays(if (since1904) 1462 else 0).plusMinutes(minutes)
            return t.toLocalDate().toString() + (if (minutes % 1440 == 0L) "" else " %02d:%02d".format(t.hour, t.minute))
        }
        return if (kind == '%') plain(Math.round(d * 10_000) / 100.0) + "%" else plain(d)
    }

    /** 78.45999999999999 → 78.46 */
    fun plain(d: Double): String = if (d.isNaN() || d.isInfinite()) "" else
        BigDecimal(d).setScale(if (kotlin.math.abs(d) < 1) 10 else 6, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString().let { if (it == "-0") "0" else it }

    // ---------------------------------------------------------------- OpenDocument spreadsheets

    fun ods(f: File): Reading = ZipFile(f).use { z ->
        val tables = ArrayList<Table>(); var left = MAX_ROWS; var cut = false
        z.each("content.xml", object : Xml() {
            var title = ""; var rows = ArrayList<List<String>>(); var row = ArrayList<String>(); val b = StringBuilder(); var cell = false; var again = 1; var value = ""; var rowAgain = 1
            override fun open(n: String, a: Attributes) {
                when (n) {
                    "table" -> { title = a.get("name").orEmpty(); rows = ArrayList() }
                    "table-row" -> { row = ArrayList(); rowAgain = a.get("number-rows-repeated")?.toIntOrNull() ?: 1 }
                    "table-cell", "covered-table-cell" -> {
                        cell = true; b.clear(); again = a.get("number-columns-repeated")?.toIntOrNull() ?: 1
                        value = a.get("date-value")?.replace("T00:00:00", "")?.replace('T', ' ') ?: a.get("value")?.takeIf { a.get("value-type") in setOf("float", "currency") }?.toDoubleOrNull()?.let { plain(it) }.orEmpty()
                    }
                    "p" -> if (cell && b.isNotEmpty()) b.append(' ')
                }
            }
            override fun characters(c: CharArray, s: Int, l: Int) { if (cell) b.append(c, s, l) }
            override fun close(n: String) {
                when (n) {
                    "table-cell", "covered-table-cell" -> { cell = false; val v = clean(value.ifBlank { b.toString() }); repeat(again.coerceAtMost(if (v.isBlank()) MAX_COLS else 50)) { if (row.size < MAX_COLS) row += v } }
                    "table-row" -> {
                        while (row.isNotEmpty() && row.last().isBlank()) row.removeAt(row.lastIndex)
                        if (row.isNotEmpty()) repeat(rowAgain.coerceAtMost(1000)) { rows += row; if (--left <= 0) { cut = true; tables += Table(title, rows); throw Enough } }
                    }
                    "table" -> if (rows.isNotEmpty()) tables += Table(title, rows)
                }
            }
        })
        Reading(tables.joinToString("\n\n") { text(it) }, tables, if (cut) "Only the first $MAX_ROWS rows were read." else "")
    }

    // ---------------------------------------------------------------- Word, PowerPoint, OpenDocument text

    /** [want]: the parts of the file to read, in order; [label] names a part ("slide 3") or is empty. */
    fun written(f: File, want: (String) -> Boolean, label: (Int) -> String): Reading = ZipFile(f).use { z ->
        val out = StringBuilder(); val tables = ArrayList<Table>()
        z.entries().toList().map { it.name }.filter(want).sortedWith(compareBy({ it.length }, { it })).forEachIndexed { i, part ->
            label(i).takeIf { it.isNotEmpty() }?.let { out.append("\n[").append(it).append("]\n") }
            z.each(part, object : Xml() {
                var on = false; var depth = 0; var rows = ArrayList<List<String>>(); var row = ArrayList<String>(); val b = StringBuilder()
                val odt = f.extension.lowercase().startsWith("od")
                override fun open(n: String, a: Attributes) {
                    when (n) {
                        "t" -> on = true
                        "p", "h" -> if (odt) on = true
                        "tab", "s" -> b.append(' ')
                        "br", "cr", "line-break" -> b.append(if (depth > 0) ' ' else '\n')
                        "tbl", "table" -> if (depth++ == 0) { flush(); rows = ArrayList() }
                        "tr", "table-row" -> if (depth == 1) row = ArrayList()
                        "tc", "table-cell" -> if (depth == 1) b.clear()
                    }
                }
                override fun characters(c: CharArray, s: Int, l: Int) { if (on) b.append(c, s, l) }
                override fun close(n: String) {
                    when (n) {
                        "t" -> on = false
                        "p", "h" -> { if (odt) on = false; if (depth > 0) b.append(' ') else flush() }
                        "tc", "table-cell" -> if (depth == 1) { row += clean(b.toString()); b.clear() }
                        "tr", "table-row" -> if (depth == 1 && row.any { it.isNotBlank() }) { rows += row; out.append(Layout.line(row)).append('\n') }
                        "tbl", "table" -> if (--depth == 0 && rows.size >= 2 && rows.maxOf { it.size } >= 2) tables += Table("table ${tables.size + 1}", rows)
                    }
                }
                fun flush() { if (b.isNotBlank()) out.append(b.trim()).append('\n'); b.clear() }
                override fun endDocument() = flush()
            })
        }
        Reading(out.toString(), tables)
    }

    // ---------------------------------------------------------------- CSV and plain text

    fun decode(b: ByteArray): String = when {
        b.size > 1 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte() -> String(b, Charsets.UTF_16LE).drop(1)
        b.size > 1 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte() -> String(b, Charsets.UTF_16BE).drop(1)
        else -> String(b, Charsets.UTF_8).removePrefix("\uFEFF").let { u -> if (u.count { it == '\uFFFD' } > u.length / 1000) String(b, runCatching { Charset.forName("windows-1252") }.getOrDefault(Charsets.ISO_8859_1)) else u }
    }

    fun csv(text: String, name: String = "sheet"): Reading {
        val head = text.lineSequence().take(30).toList()
        val sep = listOf(',', ';', '\t', '|').maxByOrNull { s -> head.map { l -> l.count { it == s } }.filter { it > 0 }.groupingBy { it }.eachCount().maxOfOrNull { it.value * 100 + it.key } ?: 0 }!!
        val rows = ArrayList<List<String>>(); var row = ArrayList<String>(); val b = StringBuilder(); var quoted = false; var i = 0; var cut = false
        fun end() { row += clean(b.toString()); b.clear() }
        while (i < text.length) {
            val c = text[i]
            when {
                quoted -> if (c == '"') { if (text.getOrNull(i + 1) == '"') { b.append('"'); i++ } else quoted = false } else b.append(c)
                c == '"' && b.isBlank() -> { b.clear(); quoted = true }
                c == sep -> end()
                c == '\n' -> { end(); if (row.any { it.isNotBlank() }) rows += row; row = ArrayList(); if (rows.size >= MAX_ROWS) { cut = true; break } }
                c != '\r' -> b.append(c)
            }
            i++
        }
        if (!cut) { end(); if (row.any { it.isNotBlank() }) rows += row }
        val t = Table(name, rows)
        return Reading(text(t), if (rows.size >= 2 && rows.maxOf { it.size } >= 2) listOf(t) else emptyList(), if (cut) "Only the first $MAX_ROWS rows were read." else "")
    }

    /** What an RTF file says, without its layout codes. */
    fun rtf(s: String): String = s
        .replace(Regex("\\{\\\\(?:fonttbl|colortbl|stylesheet|info|\\*)(?:[^\\{\\}]|\\{[^\\{\\}]*\\})*\\}"), "")
        .replace(Regex("\\\\'([0-9a-fA-F]{2})")) { String(byteArrayOf(it.groupValues[1].toInt(16).toByte()), Charset.forName("windows-1252")) }
        .replace(Regex("\\\\u(-?\\d+) ?\\??")) { ((it.groupValues[1].toInt() + 65536) % 65536).toChar().toString() }
        .replace(Regex("\\\\cell\\b ?"), " | ").replace(Regex("\\\\(par|line|row)\\b ?"), "\n").replace(Regex("\\\\tab\\b ?"), " ")
        .replace(Regex("\\\\[a-zA-Z]+-?\\d* ?|[\\{\\}\\r]"), "").replace("\\", "")

    private fun clean(s: String) = s.replace(Regex("\\s+"), " ").trim()
    private fun text(t: Table) = "[${t.name}]\n" + t.rows.joinToString("\n") { Layout.line(it) }
}
