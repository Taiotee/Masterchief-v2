package com.masterchief.v2.auto

import android.os.Environment
import android.os.StatFs
import com.masterchief.v2.SpartanApp
import java.io.File

/** The phone's own storage and, if one is in, the memory card, for the clean-up tools. USB sticks are left alone. */
object Cards {
    val phone: File get() = Environment.getExternalStorageDirectory()

    /** Memory cards that are in the phone and can be written to. */
    fun cards(): List<File> = runCatching {
        SpartanApp.instance.getExternalFilesDirs(null).filterNotNull()
            .filter { Environment.getExternalStorageState(it) == Environment.MEDIA_MOUNTED }
            .map { File(it.path.substringBefore("/Android/")) }
            .filter { it.path != phone.path && it.isDirectory }.distinctBy { it.path }
    }.getOrDefault(emptyList())

    fun roots(): List<File> = listOf(phone) + cards()

    /** The storage [path] is on, or null if that isn't there now (the card was taken out) or isn't one Spartan cleans. */
    fun rootOf(path: String, roots: List<File> = roots()): File? = CardRules.rootOf(path, roots.map { it.path })?.let { File(it) }

    fun rel(f: File) = CardRules.rel(f.path, phone.path)
    fun show(f: File) = CardRules.show(f.path, phone.path)
    fun onCard(f: File) = CardRules.onCard(f.path, phone.path)

    fun free(root: File): Long = runCatching { StatFs(root.path).availableBytes }.getOrDefault(0)
    fun total(root: File): Long = runCatching { StatFs(root.path).totalBytes }.getOrDefault(0)
}

/** Paths on the phone and on a memory card. No Android code, so CardRulesTest checks it on every build. */
internal object CardRules {
    private val VOLUME = Regex("^/storage/[^/]+")

    private fun under(path: String, root: String) = path == root || path.startsWith("$root/")

    /** [path] without the storage it's on: "DCIM/Camera/a.jpg" on the phone and on the card alike. */
    fun rel(path: String, phone: String): String =
        (if (under(path, phone)) path.removePrefix(phone) else path.replaceFirst(VOLUME, "")).trim('/')

    fun onCard(path: String, phone: String) = !under(path, phone) && VOLUME.containsMatchIn(path)

    /** For the user to read. */
    fun show(path: String, phone: String) = (if (onCard(path, phone)) "Memory card/" else "") + rel(path, phone)

    fun rootOf(path: String, roots: List<String>): String? = roots.firstOrNull { under(path, it) }

    /** Folders Smart clean never touches, wherever they are: [prot] is without the storage name, so protection follows a folder moved to the card. */
    fun isProtected(rel: String, prot: List<String>): Boolean {
        val r = rel.lowercase()
        if (r.startsWith("documents") || r.contains("spartanos") || r.startsWith(".spartanbin")) return true
        return prot.any { val x = it.lowercase(); r == x || r.startsWith("$x/") }
    }
}
