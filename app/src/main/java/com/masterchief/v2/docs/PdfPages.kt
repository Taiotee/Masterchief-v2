package com.masterchief.v2.docs

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition

/** A PDF's text page by page: tables in columns, ordinary pages in their own reading order. */
internal object PdfPages {
    private class Spots : PDFTextStripper() {
        val words = ArrayList<Layout.Word>()
        init { sortByPosition = true }
        override fun writeString(text: String, p: MutableList<TextPosition>) {
            // a run of letters may hold several words, or be spread over two columns without a space between
            val b = StringBuilder(); var x0 = 0f; var x1 = 0f; var y = 0f; var h = 0f
            fun end() { if (b.isNotBlank()) words += Layout.Word(b.toString().trim(), x0, x1, y, h); b.clear() }
            for (t in p) {
                val s = t.unicode ?: continue; val size = t.fontSizeInPt.let { if (it in 2f..200f) it else maxOf(t.heightDir * 1.4f, 4f) }
                if (s.isBlank()) { end(); continue }
                if (b.isNotEmpty() && t.xDirAdj - x1 > 0.25f * size) end()
                if (b.isEmpty()) { x0 = t.xDirAdj; y = t.yDirAdj; h = size }
                b.append(s); x1 = t.xDirAdj + t.widthDirAdj
            }
            end()
        }
    }

    fun words(doc: PDDocument, page: Int): List<Layout.Word> = Spots().run { startPage = page; endPage = page; getText(doc); words }

    fun read(doc: PDDocument, maxChars: Int): Reading {
        val out = StringBuilder(); val tables = ArrayList<Table>(); var page = 1; val n = doc.numberOfPages
        while (page <= n && out.length < maxChars) {
            val laid = runCatching {
                Layout.page(words(doc, page), "page $page")
            }.getOrNull()
            val text = laid?.text ?: PDFTextStripper().run { startPage = page; endPage = page; getText(doc) }
            laid?.let { tables += it.tables }
            if (text.isNotBlank()) out.append("\n[page $page of $n]\n").append(text)
            page++
        }
        return Reading(out.toString(), tables, if (page <= n) "Only pages 1 to ${page - 1} of $n were read, because the document is very long." else "")
    }
}
