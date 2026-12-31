package com.masterchief.v2.storage

import java.io.File
import java.io.IOException

/**
 * The card's test: fill it, read all of it back. A full one may take several nights, so it can stop anywhere and go on later; [saved] is all
 * it needs for that. No Android code, so CardTrialTest runs it against cards that are fine, too small, full and failing.
 */
internal class CardTrial(
    private val dir: File,
    private val block: Int = CardRules.BLOCK,
    private val per: Int = 1024,                                // blocks in one file: 1 GB
    /** Free space on the card, or null: it has been taken out. */
    private val free: () -> Long?,
    private val stop: () -> Boolean,
    private val save: (String) -> Unit,
    private val show: (step: Int, did: Long, of: Long, sinceStart: Long) -> Unit,
) {
    class State(val salt: Long, val was: Long, var blocks: Long, var wrote: Long, var read: Long) {
        val percent get() = if (blocks <= 0) 0 else (wrote + read) * 50 / blocks
        override fun toString() = "$salt|$was|$blocks|$wrote|$read"
        companion object { fun of(s: String?): State? = s?.split('|')?.mapNotNull { it.toLongOrNull() }?.takeIf { it.size == 5 }?.let { State(it[0], it[1], it[2], it[3], it[4]) } }
    }
    sealed interface End
    object Paused : End
    /** It kept [blocks]. */
    class Good(val blocks: Long) : End
    /** It was fine up to [after] blocks. */
    class Bad(val after: Long) : End

    private fun file(b: Long) = File(dir, "%06d.bin".format(java.util.Locale.US, b / per))

    /** Is everything written so far still there? If not it has to start again: that says nothing against the card. */
    fun intact(t: State): Boolean = t.wrote > 0 && (0 until (t.wrote + per - 1) / per).all { file(it * per).length() == minOf(per.toLong(), t.wrote - it * per) * block }

    fun run(t: State): End {
        val b = ByteArray(block); val r = ByteArray(block)
        val first = t.wrote
        while (t.wrote < t.blocks && !stop()) {
            var at = t.wrote
            try {
                file(at).outputStream().use { o ->
                    for (i in 0 until per) {
                        if (at >= t.blocks || stop()) break
                        CardRules.fill(at, t.salt, b); o.write(b); at++
                        if (at % 32 == 0L) show(1, at, t.blocks, at - first)
                    }
                    o.fd.sync()
                }
            } catch (e: IOException) {
                val left = free() ?: throw IOException("the memory card was taken out")
                if (left > 2L * per * block) return Bad(at)          // room left, and yet it takes no more
                file(at).delete(); at = t.wrote; t.blocks = at
                if (at == 0L) throw e
            }
            // only whole files count, so that it can go on from there
            if (at >= t.blocks || at % per == 0L) { t.wrote = at; save(t.toString()) }
        }
        val from = t.read
        while (t.wrote >= t.blocks && t.read < t.blocks && !stop()) {
            var at = t.read; var wrong = false
            try {
                file(at).inputStream().use { i ->
                    for (x in 0 until per) {
                        if (at >= t.blocks || stop()) break
                        var n = 0
                        while (n < block) { val g = i.read(r, n, block - n); if (g < 0) break; n += g }
                        CardRules.fill(at, t.salt, b)
                        if (n < block || !b.contentEquals(r)) { wrong = true; break }
                        at++
                        if (at % 32 == 0L) show(2, at, t.blocks, at - from)
                    }
                }
            } catch (e: IOException) { if (free() == null) throw IOException("the memory card was taken out"); wrong = true }
            if (wrong) return Bad(at)
            if (at >= t.blocks || at % per == 0L) { t.read = at; save(t.toString()) }
        }
        return if (t.blocks > 0 && t.read >= t.blocks) Good(t.blocks) else Paused
    }
}
