package com.masterchief.v2.docs

import android.content.Context
import android.content.Intent
import android.os.Environment
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.masterchief.v2.phone.Capability
import com.masterchief.v2.phone.PhoneData
import java.io.File

/** Finding, reading and opening the user's files for Cortana. */
object Docs {

    private const val PART = 24_000

    private val root get() = Environment.getExternalStorageDirectory()

    fun shared(context: Context) = File(context.filesDir, "shared").apply { mkdirs() }

    /** A path as the AI gave it (absolute, relative to storage, or a bare file name) → the file. */
    fun resolve(context: Context, given: String): File? {
        val g = given.trim().trim('"', '\'').removePrefix("file://")
        listOf(File(g), File(root, g.removePrefix("/")), File(shared(context), g)).firstOrNull { it.isFile }?.let { return it }
        // a bare name: best index match, else newest file with that name
        DocIndex.search(context, File(g).nameWithoutExtension, 5).firstOrNull { File(it.path).name.equals(File(g).name, true) }
            ?.let { return File(it.path) }
        return null
    }

    suspend fun find(context: Context, query: String, limit: Int): String {
        if (!Capability.FILES.granted(context)) return "NO ACCESS: All files permission is off. Tell the user to enable it in Spartan OS → Systems → Permissions & startup → Phone Access."
        val n = limit.coerceIn(1, 25)
        val hits = DocIndex.search(context, query, n)
        val names = PhoneData.searchFiles(context, query.trim(), n)
        val sb = StringBuilder()
        if (hits.isNotEmpty()) {
            sb.append("DOCUMENTS MATCHING BY NAME OR CONTENT (best first):\n")
            hits.forEachIndexed { i, h -> sb.append("${i + 1}. ").append(DocIndex.describe(h)).append('\n') }
        }
        if (!names.startsWith("No files")) sb.append("\nFILES WITH THAT IN THEIR NAME:\n").append(names)
        if (sb.isEmpty()) sb.append("Nothing found for \"$query\". Try other keywords (synonyms, the sender, a month, an amount).")
        if (DocIndex.count(context) == 0) sb.append("\n(Note: the document index is still empty, so only file names were searched. It builds in the background; the user can tap Index now in Systems → Automations → Documents & Photos.)")
        return sb.toString().trim()
    }

    suspend fun read(context: Context, path: String, part: Int): String {
        val f = resolve(context, path) ?: return "File not found: $path. Use find_files first and pass the path exactly."
        if (!f.path.startsWith(context.filesDir.path) && !Capability.FILES.granted(context)) return "NO ACCESS: All files permission is off."
        val text = DocText.extract(context, f, 400_000, ocr = true)
        if (text.isBlank()) return "${f.name}: no readable text (it may be a photo without text, an old .doc/.xls format, or password-protected)."
        val parts = (text.length + PART - 1) / PART
        val p = part.coerceIn(1, parts)
        val body = text.substring((p - 1) * PART, minOf(text.length, p * PART))
        return "FILE: ${f.name} (${DocText.kind(f)}, ${PhoneData.size(f.length())}) — part $p of $parts" +
            (if (parts > 1 && p < parts) " (ask for part ${p + 1} to continue)" else "") + "\n\n" + body
    }

    fun open(context: Context, path: String): String {
        val f = resolve(context, path) ?: return "File not found: $path"
        return try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", f)
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "*/*"
            val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(view)
            } catch (_: android.content.ActivityNotFoundException) {
                context.startActivity(Intent.createChooser(view, f.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            "Opened ${f.name} on screen."
        } catch (e: Exception) {
            "Couldn't open ${f.name}: ${e.message}"
        }
    }
}
