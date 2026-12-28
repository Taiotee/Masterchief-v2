package com.masterchief.v2.docs

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipFile

/** Pulls readable text out of documents and pictures of documents, on the phone. */
object DocText {

    val TEXT = setOf("txt", "md", "csv", "tsv", "log", "json", "xml", "html", "htm", "rtf", "srt", "ini", "yaml", "yml")
    val OFFICE = setOf("docx", "xlsx", "pptx", "odt", "ods", "odp", "epub")
    val PDF = setOf("pdf")
    val IMAGES = setOf("jpg", "jpeg", "png", "webp", "bmp", "heic", "heif")

    val DOCUMENTS = TEXT + OFFICE + PDF

    fun ext(f: File) = f.extension.lowercase()

    fun kind(f: File): String = when (ext(f)) {
        in PDF -> "PDF"
        "docx", "odt" -> "Word document"
        "xlsx", "ods", "csv", "tsv" -> "spreadsheet"
        "pptx", "odp" -> "presentation"
        "epub" -> "e-book"
        in IMAGES -> "image"
        else -> "text file"
    }

    private var pdfReady = false

    /**
     * Text of [f], at most [maxChars]. [ocr] also reads text in images and scanned PDFs.
     * Returns "" when there is no readable text.
     */
    suspend fun extract(context: Context, f: File, maxChars: Int, ocr: Boolean): String = withContext(Dispatchers.IO) {
        val text = when (ext(f)) {
            in TEXT -> readChars(f, maxChars).let { if (ext(f) in setOf("html", "htm", "xml")) stripTags(it) else it }
            in PDF -> pdf(context, f, maxChars).ifBlank { if (ocr) pdfOcr(context, f, maxChars) else "" }
            "docx" -> zipXml(f, maxChars) { it == "word/document.xml" || it.startsWith("word/header") || it.startsWith("word/footer") }
            "xlsx" -> zipXml(f, maxChars) { it == "xl/sharedStrings.xml" || it.startsWith("xl/worksheets/sheet") }
            "pptx" -> zipXml(f, maxChars) { it.startsWith("ppt/slides/slide") && it.endsWith(".xml") }
            "odt", "ods", "odp" -> zipXml(f, maxChars) { it == "content.xml" }
            "epub" -> zipXml(f, maxChars) { it.endsWith(".xhtml") || it.endsWith(".html") }
            in IMAGES -> if (ocr) imageOcr(f) else ""
            else -> ""
        }
        tidy(text).take(maxChars)
    }

    // ---------------------------------------------------------------- reading a document properly

    private const val SCAN_PAGES = 40
    @Volatile private var lastKey = ""
    @Volatile private var last: Reading? = null

    /** Whether [f] is a kind of file that [read] understands. */
    fun readable(f: File) = ext(f) in DOCUMENTS + IMAGES + setOf("xls", "doc", "xlsm", "docm", "pptm", "eml")

    /**
     * The whole document with its tables in columns, for answering questions about it. Slower than [extract], which only
     * feeds the search. The last one is kept, as a question is rarely the only one.
     */
    suspend fun read(context: Context, f: File, maxChars: Int = 600_000): Reading = withContext(Dispatchers.IO) {
        val key = "${f.path}|${f.length()}|${f.lastModified()}"
        last?.takeIf { lastKey == key }?.let { return@withContext it }
        val zip = runCatching { f.inputStream().use { it.read() == 'P'.code && it.read() == 'K'.code } }.getOrDefault(false)
        val r = try {
            when (val e = ext(f)) {
                in PDF -> pdfPages(context, f, maxChars)
                "xlsx", "xlsm" -> Office.xlsx(f)
                "ods" -> Office.ods(f)
                "docx", "docm" -> Office.written(f, { it == "word/document.xml" || it == "word/footnotes.xml" }) { "" }
                "pptx", "pptm" -> Office.written(f, { it.startsWith("ppt/slides/slide") && it.endsWith(".xml") }) { "slide ${it + 1}" }
                "odt", "odp" -> Office.written(f, { it == "content.xml" }) { "" }
                "epub" -> Reading(extract(context, f, maxChars, false), emptyList())
                in IMAGES -> picture(f)
                // banks often give these names to files that are something else inside
                "xls" -> if (zip) Office.xlsx(f) else words(f, maxChars, "csv") ?: Reading("", emptyList(), OLD)
                "doc" -> if (zip) Office.written(f, { it == "word/document.xml" }) { "" } else words(f, maxChars, "rtf") ?: Reading("", emptyList(), OLD)
                else -> words(f, maxChars, e) ?: Reading("", emptyList(), "This kind of file can't be read.")
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException) {
            Reading("", emptyList(), "It's locked with a password. Ask the user to open it in their PDF app and save or print it as a new PDF without the password; never ask for the password.")
        } catch (e: OutOfMemoryError) {
            com.masterchief.v2.update.CrashWatch.caught(e)
            Reading("", emptyList(), "It's too big for this phone's memory.")
        } catch (e: Error) {
            com.masterchief.v2.update.CrashWatch.caught(e)
            Reading("", emptyList(), "It couldn't be read: something in it is too much for this phone.")
        } catch (e: Exception) {
            Reading("", emptyList(), "It couldn't be read (${e.message ?: "damaged file"}).")
        }
        val text = tidy(r.text)
        val whole = Reading(text.take(maxChars), r.tables, listOf(r.note, if (text.length > maxChars) "Only the first part of the text was kept, because the document is very long." else "").filter { it.isNotEmpty() }.joinToString(" "))
        if (text.isNotBlank()) { last = whole; lastKey = key }
        whole
    }

    private const val OLD = "It's an old Office file (.doc or .xls). Ask the user to save it as .docx, .xlsx, CSV or PDF."

    /** Text files; null if it isn't text. */
    private fun words(f: File, maxChars: Int, e: String): Reading? {
        val b = f.inputStream().use { s -> val o = java.io.ByteArrayOutputStream(); val buf = ByteArray(65536); while (o.size() < maxChars * 4L) { val n = s.read(buf); if (n < 0) break; o.write(buf, 0, n) }; o.toByteArray() }
        val s = Office.decode(b)
        if (s.take(4000).count { it == '\u0000' || it == '\uFFFD' } > 20) return null
        return when {
            s.trimStart().startsWith("{\\rtf") -> Reading(Office.rtf(s), emptyList())
            e in setOf("html", "htm", "xml") || Regex("(?i)^\\s*(<!doctype html|<html|<table)").containsMatchIn(s) -> {
                val rows = Regex("(?is)<tr\\b.*?</tr>").findAll(s).map { r -> Regex("(?is)<t[dh]\\b.*?</t[dh]>").findAll(r.value).map { stripTags(it.value).replace(Regex("\\s+"), " ").trim() }.toList() }.filter { r -> r.any { it.isNotBlank() } }.toList()
                Reading(stripTags(s.replace(Regex("(?i)</t[dh]>"), " | ").replace(Regex("(?i)</(p|div|tr|li|h\\d)>"), "\n")), if (rows.size >= 2 && rows.maxOf { it.size } >= 2) listOf(Table("table", rows)) else emptyList())
            }
            e in setOf("csv", "tsv") -> Office.csv(s)
            else -> Reading(s, emptyList())
        }
    }

    private suspend fun pdfPages(context: Context, f: File, maxChars: Int): Reading {
        if (!pdfReady) { PDFBoxResourceLoader.init(context.applicationContext); pdfReady = true }
        val (r, pages) = PDDocument.load(f).use { PdfPages.read(it, maxChars) to it.numberOfPages }
        // hardly any letters: it's a scan, so read the pictures of the pages
        if (r.text.count { it.isLetterOrDigit() } > 60 * pages.coerceAtMost(5)) return r
        val scan = scanned(f, maxChars)
        return if (scan.text.length > r.text.length) scan else r
    }

    private suspend fun scanned(f: File, maxChars: Int): Reading = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
        PdfRenderer(fd).use { r ->
            val out = StringBuilder(); val tables = ArrayList<Table>(); val n = r.pageCount; var i = 0
            while (i < minOf(n, SCAN_PAGES) && out.length < maxChars) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val bmp = r.openPage(i).use { p ->
                    val scale = 2200f / maxOf(p.width, p.height)
                    Bitmap.createBitmap((p.width * scale).toInt().coerceAtLeast(1), (p.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888).also {
                        it.eraseColor(Color.WHITE); p.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    }
                }
                val t = laidOut(bmp, "page ${i + 1}"); bmp.recycle()
                if (t.text.isNotBlank()) { out.append("\n[page ${i + 1} of $n]\n").append(t.text); tables += t.tables }
                i++
            }
            Reading(out.toString(), tables, "This is a scan: its text was recognised from pictures, so a letter or number may be wrong." + (if (i < n) " Only pages 1 to $i of $n were read." else ""))
        }
    }

    private suspend fun picture(f: File): Reading {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 3300) sample *= 2
        var bmp = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return Reading("", emptyList(), "The picture couldn't be opened.")
        // photos are often stored lying down, with a note on how to turn them
        val turn = runCatching { android.media.ExifInterface(f.path).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1) }.getOrDefault(1).let { when (it) { 3 -> 180f; 6 -> 90f; 8 -> 270f; else -> 0f } }
        if (turn != 0f) bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, android.graphics.Matrix().apply { postRotate(turn) }, true).also { if (it !== bmp) bmp.recycle() }
        val r = laidOut(bmp, "picture"); bmp.recycle()
        return Reading(r.text, r.tables, "This is a picture: its text was recognised, so a letter or number may be wrong.")
    }

    /** Recognised text with its tables in columns. */
    private suspend fun laidOut(b: Bitmap, name: String): Reading {
        val t = runCatching { recognizer.process(InputImage.fromBitmap(b, 0)).await() }.getOrNull() ?: return Reading("", emptyList())
        val slopes = ArrayList<Float>(); val words = ArrayList<Layout.Word>()
        for (l in t.textBlocks.flatMap { it.lines }) {
            val c = l.cornerPoints?.takeIf { it.size == 4 } ?: continue
            val h = kotlin.math.hypot((c[3].x - c[0].x).toFloat(), (c[3].y - c[0].y).toFloat()).coerceAtLeast(4f)
            val ax = (c[0].x + c[3].x) / 2f; val ay = (c[0].y + c[3].y) / 2f; val bx = (c[1].x + c[2].x) / 2f; val by = (c[1].y + c[2].y) / 2f
            if (bx - ax > 5 * h) slopes += Layout.slope(ax, ay, bx, by)
            for (e in l.elements) {
                val r = e.boundingBox ?: continue; val m = r.exactCenterX()
                // the height of the line at this word: a comma or a dash by itself would stand too low or too high
                val y = if (bx - ax < 1f) r.exactCenterY() else ay + (by - ay) * (m - ax) / (bx - ax)
                words += Layout.Word(e.text, r.left.toFloat(), r.right.toFloat(), y, h)
            }
        }
        return runCatching { Layout.page(Layout.straighten(words, slopes), name) }.getOrNull() ?: Reading(t.text, emptyList())
    }

    private fun readChars(f: File, max: Int): String = f.bufferedReader().use { r ->
        val buf = CharArray(8192)
        val sb = StringBuilder()
        while (sb.length < max) {
            val n = r.read(buf)
            if (n < 0) break
            sb.append(buf, 0, n)
        }
        sb.toString()
    }

    private fun pdf(context: Context, f: File, maxChars: Int): String = runCatching {
        if (!pdfReady) { PDFBoxResourceLoader.init(context.applicationContext); pdfReady = true }
        PDDocument.load(f).use { doc ->
            val stripper = PDFTextStripper()
            val sb = StringBuilder()
            var page = 1
            while (page <= doc.numberOfPages && sb.length < maxChars) {
                stripper.startPage = page; stripper.endPage = page
                val t = stripper.getText(doc)
                if (t.isNotBlank()) sb.append("\n[page $page]\n").append(t)
                page++
            }
            sb.toString()
        }
    }.getOrDefault("")

    /** Scanned PDFs: render the first pages and read them with text recognition. */
    private suspend fun pdfOcr(context: Context, f: File, maxChars: Int): String = runCatching {
        ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { r ->
                val sb = StringBuilder()
                for (i in 0 until minOf(r.pageCount, 8)) {
                    if (sb.length >= maxChars) break
                    val bmp = r.openPage(i).use { p ->
                        val scale = 1600f / maxOf(p.width, p.height)
                        val b = Bitmap.createBitmap((p.width * scale).toInt().coerceAtLeast(1), (p.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                        b.eraseColor(Color.WHITE)
                        p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        b
                    }
                    val t = ocrBitmap(bmp)
                    bmp.recycle()
                    if (t.isNotBlank()) sb.append("\n[page ${i + 1}]\n").append(t)
                }
                sb.toString()
            }
        }
    }.getOrDefault("")

    private suspend fun imageOcr(f: File): String = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2200) sample *= 2
        val bmp = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return@runCatching ""
        ocrBitmap(bmp).also { bmp.recycle() }
    }.getOrDefault("")

    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    /** The words in one photo from the gallery, turned the right way up. */
    suspend fun photo(c: Context, uri: android.net.Uri): String = runCatching { recognizer.process(InputImage.fromFilePath(c, uri)).await().text }.getOrDefault("")

    private suspend fun ocrBitmap(b: Bitmap): String =
        runCatching { recognizer.process(InputImage.fromBitmap(b, 0)).await().text }.getOrDefault("")

    private fun zipXml(f: File, maxChars: Int, want: (String) -> Boolean): String = runCatching {
        ZipFile(f).use { z ->
            val sb = StringBuilder()
            z.entries().toList().filter { want(it.name) }.sortedWith(compareBy({ it.name.length }, { it.name })).forEach { e ->
                if (sb.length >= maxChars) return@forEach
                // a small file can unpack to hundreds of megabytes: only as much as the search can use
                val xml = z.getInputStream(e).bufferedReader().use { r ->
                    val most = maxOf(500_000, maxChars * 10); val b = StringBuilder(); val buf = CharArray(16_384)
                    while (b.length < most) { val n = r.read(buf); if (n < 0) break; b.append(buf, 0, n) }
                    b.toString()
                }
                sb.append(stripTags(xml.replace(Regex("</(w:p|a:p|text:p|text:h|p|div|h\\d|li|tr|row)>"), "\n").replace(Regex("<(w:tab|c |v>)"), " <$1"))).append('\n')
            }
            sb.toString()
        }
    }.getOrDefault("")

    private fun stripTags(s: String): String = s
        .replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
        .replace(Regex("(?i)<br\\s*/?>"), "\n")
        .replace(Regex("<[^>]+>"), " ")
        .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&apos;", "'").replace("&#39;", "'")

    private fun tidy(s: String) = s
        .replace(Regex("[ \\t\\x0B\\f\\r]+"), " ")
        .replace(Regex(" ?\\n ?"), "\n")
        .replace(Regex("\\n{3,}"), "\n\n")
        .trim()
}
