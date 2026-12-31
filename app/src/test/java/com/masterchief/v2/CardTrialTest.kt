package com.masterchief.v2

import com.masterchief.v2.storage.CardTrial
import com.masterchief.v2.storage.CardTrial.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** The memory card's test, on small pretend cards: 16 blocks of 64 bytes in a file. */
class CardTrialTest {
    private val dir = kotlin.io.path.createTempDirectory().toFile().apply { deleteOnExit() }
    private var saved = ""
    private fun trial(free: () -> Long? = { 0 }, stop: () -> Boolean = { false }) = CardTrial(dir, 64, 16, free, stop, { saved = it }, { _, _, _, _ -> })
    private fun new() = State(77, 5, 50, 0, 0)
    private fun file(n: Int) = File(dir, "%06d.bin".format(n))

    @Test fun aGoodCard() {
        val end = trial().run(new())
        assertEquals(50L, (end as CardTrial.Good).blocks); assertEquals(100L, State.of(saved)!!.percent); assertEquals(4, dir.list()!!.size); assertEquals(2 * 64L, file(3).length())
    }

    @Test fun stoppedAtAnyPointItGoesOnFromThere() {
        for (every in listOf(23, 40, 77)) {
            dir.listFiles()!!.forEach { it.delete() }
            var t = new(); var end: CardTrial.End = CardTrial.Paused; var nights = 0
            while (end is CardTrial.Paused && nights++ < 50) {
                var left = every
                end = trial(stop = { left-- <= 0 }).run(t)
                if (end is CardTrial.Paused) { t = State.of(saved.ifEmpty { t.toString() })!!; if (t.wrote > 0) assertTrue("night $nights", trial().intact(t)) }
            }
            assertTrue("every $every", end is CardTrial.Good); assertTrue(nights > 1)
        }
    }

    /** Filled, not yet read back. */
    private fun written(): State {
        val t = new()
        assertTrue(trial(stop = { t.wrote >= t.blocks }).run(t) is CardTrial.Paused); assertEquals(50L, t.wrote); assertEquals(0L, t.read)
        return t
    }

    @Test fun aFakeOneThatWritesOverItsOwnBeginning() {
        val t = written(); file(2).copyTo(file(0), overwrite = true)
        assertEquals(0L, (trial().run(t) as CardTrial.Bad).after)
    }

    @Test fun oneWrongByte() {
        val t = written(); RandomAccessFile(file(1), "rw").use { it.seek(3 * 64 + 9); val b = it.read(); it.seek(3 * 64 + 9); it.write(b xor 1) }
        assertEquals(19L, (trial().run(t) as CardTrial.Bad).after)
    }

    @Test fun oneThatLosesTheEnd() {
        val t = written(); file(2).writeBytes(ByteArray(16 * 64))
        assertEquals(32L, (trial().run(t) as CardTrial.Bad).after)
    }

    @Test fun missingFilesMeanStartingAgain() {
        val t = written(); assertTrue(trial().intact(t))
        file(3).delete(); assertFalse(trial().intact(t)); assertFalse("nothing written yet", trial().intact(new()))
    }

    @Test fun takenOutIsNotTheCardsFault() {
        val t = written(); dir.listFiles()!!.forEach { it.delete() }
        val e = runCatching { trial(free = { null }).run(t) }.exceptionOrNull()
        assertTrue(e is IOException && "taken out" in e.message!!)
    }

    @Test fun fullOrRefusing() {
        // the third file can't be written: a folder is in its place
        file(2).mkdirs()
        assertEquals("room left, and yet it takes no more", 32L, (trial(free = { 1_000_000 }).run(new()) as CardTrial.Bad).after)
        dir.listFiles()!!.filter { it.isFile }.forEach { it.delete() }; file(2).mkdirs()
        assertEquals("simply full a little early", 32L, (trial(free = { 100 }).run(new()) as CardTrial.Good).blocks)
    }
}
