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
                val xml = z.getInputStream(e).bufferedReader().use { it.readText() }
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
