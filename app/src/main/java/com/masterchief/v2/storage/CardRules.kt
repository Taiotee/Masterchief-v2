package com.masterchief.v2.storage

/** What may go to the memory card, and how a card is tested. No Android code, so CardRulesTest checks it on every build. */
internal object CardRules {
    /** Copies kept on the card go in here; the gallery and the document finder leave it out, or everything would show up twice. */
    const val BACKUP = "Spartan backup"
    const val TEST = ".spartan-card-test"
    const val PART = ".spartan-part"

    enum class Kind(val label: String) { VIDEOS("videos"), PHOTOS("photos"), SCREENSHOTS("screenshots"), DOWNLOADS("downloads"), MUSIC("music"), DOCUMENTS("documents") }

    private val VIDEO = setOf("mp4", "mkv", "mov", "3gp", "avi", "webm", "m4v")
    private val PHOTO = setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp", "dng")
    private val SOUND = setOf("mp3", "m4a", "aac", "wav", "ogg", "opus", "flac", "amr")

    /**
     * What a file is, by its place in the storage ("DCIM/Camera/x.jpg"); null = it stays where it is. Apps look for their own files on the phone
     * (WhatsApp would show them as missing), so nothing in Android/ is ever moved, nor anything hidden or of Spartan's own.
     */
    fun kind(rel: String): Kind? {
        val parts = rel.split('/')
        if (parts.any { it.startsWith(".") }) return null
        val low = rel.lowercase()
        if (low.startsWith("android/") || low.startsWith("whatsapp/") || "spartanos" in low || parts.first() == BACKUP) return null
        val ext = low.substringAfterLast('.', "")
        return when {
            "/screenshots/" in "/$low" && ext in PHOTO -> Kind.SCREENSHOTS
            low.startsWith("download/") -> Kind.DOWNLOADS
            low.startsWith("documents/") -> Kind.DOCUMENTS
            low.startsWith("music/") && ext in SOUND -> Kind.MUSIC
            !low.startsWith("dcim/") && !low.startsWith("pictures/") && !low.startsWith("movies/") -> null
            ext in VIDEO -> Kind.VIDEOS
            ext in PHOTO -> Kind.PHOTOS
            else -> null
        }
    }

    /** "videos, photos" as the AI or the user put it. Empty: nothing recognised. */
    fun kinds(said: String): Set<Kind> {
        val low = said.lowercase()
        return Kind.entries.filter { k -> k.label.dropLast(if (k == Kind.MUSIC) 0 else 1) in low || (k == Kind.PHOTOS && ("picture" in low || "image" in low)) ||
            (k == Kind.VIDEOS && "film" in low) }.toSet() + (if (Regex("\\b(?:media|everything|all)\\b").containsMatchIn(low)) setOf(Kind.PHOTOS, Kind.VIDEOS) else emptySet())
    }

    /** Which of these fit, oldest first. [sizes]: in that order. [room]: free on the other side; [spare]: what must stay free there. */
    fun fit(sizes: List<Long>, room: Long, spare: Long): Int {
        var left = room - spare
        for ((i, s) in sizes.withIndex()) { left -= s; if (left < 0) return i }
        return sizes.size
    }

    /**
     * Fake cards claim more than they have, and lose whatever goes beyond it. Nobody can tell where on the card the next file will land, so a card
     * that was only filled in part ([tested]: how full it was when it still kept everything) hasn't proved itself.
     */
    fun proven(tested: Long, total: Long) = total > 0 && tested >= total / 100 * 98

    // ---------------------------------------------------------------- the test pattern

    const val BLOCK = 1 shl 20
    /** Fills [b] with bytes that are different for every [block], so a card that writes one over another is caught. */
    fun fill(block: Long, salt: Long, b: ByteArray) {
        var x = (block + 1) * -0x61c8864680b583ebL xor salt
        if (x == 0L) x = 1
        var i = 0
        while (i + 8 <= b.size) {
            x = x xor (x shl 13); x = x xor (x ushr 7); x = x xor (x shl 17)
            var v = x
            for (k in 0 until 8) { b[i + k] = v.toByte(); v = v ushr 8 }
            i += 8
        }
    }

    /** "about 3 hours", "about 20 minutes". */
    fun about(ms: Long): String {
        val min = (ms + 30_000) / 60_000
        return when { min < 1 -> "under a minute"; min == 1L -> "about a minute"; min < 90 -> "about $min minutes"; else -> "about ${(min + 30) / 60} hours" }
    }

    /** A free name next to one that is taken: "a.jpg" → "a (2).jpg". */
    fun other(name: String, taken: (String) -> Boolean): String {
        if (!taken(name)) return name
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        var n = 2
        while (taken(name.substring(0, dot) + " ($n)" + name.substring(dot))) n++
        return name.substring(0, dot) + " ($n)" + name.substring(dot)
    }
}
