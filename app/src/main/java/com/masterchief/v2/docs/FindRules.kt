package com.masterchief.v2.docs

import kotlin.math.ln
import kotlin.math.min

/** How documents are looked up: the words that count, what else they may be written as, and which file fits best. No Android code: FindRulesTest checks it. */
object FindRules {
    private val STOP = setOf("the", "a", "an", "my", "me", "i", "of", "for", "from", "in", "on", "to", "and", "or", "with", "about", "that", "this", "it", "is", "was", "by", "at", "all", "any",
        "file", "files", "document", "documents", "please", "find", "show", "get", "latest", "newest", "last", "recent")
    private val MONTHS = listOf("january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december")

    /** The words of a search; each with the other ways it may be written ("march" → "mar"). */
    fun terms(q: String): List<List<String>> {
        val all = q.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 2 }.distinct()
        return all.filter { it !in STOP }.ifEmpty { all }.take(12).map { t ->
            val m = MONTHS.indexOfFirst { it == t || (t.length >= 3 && it.startsWith(t)) }
            if (m >= 0) listOf(t, MONTHS[m], MONTHS[m].take(3)).distinct() else listOf(t)
        }
    }

    enum class Type(val ext: Set<String>) {
        PDF(setOf("pdf")), WORD(setOf("doc", "docx", "docm", "odt", "rtf")), SPREADSHEET(setOf("xls", "xlsx", "xlsm", "ods", "csv", "tsv")), PRESENTATION(setOf("ppt", "pptx", "pptm", "odp")),
        PICTURE(setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "bmp")), TEXT(setOf("txt", "md", "html", "htm", "json", "xml", "log"));
    }
    fun type(s: String): Type? {
        val t = s.trim().lowercase().trimStart('.'); if (t.isEmpty()) return null
        return when {
            "pdf" in t -> Type.PDF
            t.startsWith("excel") || t.startsWith("spread") || t.startsWith("sheet") || "table" in t -> Type.SPREADSHEET
            t.startsWith("word") || t.startsWith("letter") -> Type.WORD
            t.startsWith("power") || t.startsWith("present") || t.startsWith("slide") -> Type.PRESENTATION
            t.startsWith("pic") || t.startsWith("photo") || t.startsWith("image") || t.startsWith("screen") || t.startsWith("scan") -> Type.PICTURE
            else -> Type.entries.firstOrNull { t in it.ext } ?: if (t.startsWith("text")) Type.TEXT else null
        }
    }

    /**
     * How well a file fits: [inText] says which of the [words] its text holds, [times] how often in all. Holding every word
     * counts more than holding one of them many times, and a name says more than a mention.
     */
    fun score(words: List<List<String>>, name: String, folder: String, inText: Set<Int>, times: Int, ageDays: Double): Double {
        val n = name.lowercase(); val f = folder.lowercase()
        var s = 0.0; var found = 0
        words.forEachIndexed { i, w ->
            val a = w.any { it in n }; val b = w.any { it in f }; val c = i in inText
            if (a) s += 5.0; if (b) s += 1.5; if (c) s += 3.0
            if (a || b || c) found++
        }
        if (found == words.size) s += 6.0
        return s + min(2.0, ln(1.0 + times) / 2) + 2.0 / (1 + ageDays.coerceAtLeast(0.0) / 30)
    }

    private val DATE = Regex("\\b(?:\\d{1,2}(?:st|nd|rd|th)?[ \\-](?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*[ \\-,]{1,2}(?:20)?\\d{2}|\\d{1,2}/\\d{1,2}/(?:20)?\\d{2}|20\\d{2}-\\d{2}-\\d{2})\\b", RegexOption.IGNORE_CASE)

    /** How a document starts and which dates it covers, so that one statement can be told from the next. */
    fun about(text: String): String {
        val start = text.replace(Regex("\\[page \\d+(?: of \\d+)?\\]"), " ").replace(Regex("\\s+"), " ").trim().take(110)
        val dates = DATE.findAll(text.take(6000)).map { it.value.replace(Regex("\\s+"), " ") }.distinct().toList()
        return listOf(if (start.isEmpty()) "" else "starts: “$start”", when (dates.size) { 0 -> ""; 1 -> "dated ${dates[0]}"; else -> "dates ${dates.first()} … ${dates.last()}" }).filter { it.isNotEmpty() }.joinToString("; ")
    }

    /** Several paths in one: separated by | or line breaks. */
    fun paths(s: String) = s.split('|', '\n').map { it.trim().trim('"', '\'') }.filter { it.isNotEmpty() }.distinct()
}
