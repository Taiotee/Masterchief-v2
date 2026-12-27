package com.masterchief.v2

import com.masterchief.v2.voice.TinyEar
import com.masterchief.v2.voice.WakeSteps
import com.masterchief.v2.voice.WakeSteps.Who
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

class WakeStepsTest {
    private fun ear() = TinyEar(listOfNotNull("src/main/assets/wake.bin", "app/src/main/assets/wake.bin", System.getenv("WAKE_BIN")).map { File(it) }.first { it.exists() }.readBytes())

    /** A made-up sound: hiss with a rising tone that gets louder and softer. */
    private fun sound(n: Int): ShortArray {
        var s = 12345L
        return ShortArray(n) { i ->
            s = (s * 1103515245 + 12345) and 0x7fffffff
            val sweep = 300 + 2200 * ((i % 8000) / 8000.0)
            ((s shr 16) % 600 - 300 + (if ((i / 4000) % 2 == 1) 4000 else 800) * sin(2 * PI * sweep * (i % 8000) / 16000)).toInt().toShort()
        }
    }
    private fun hiss(n: Int, level: Int, seed: Long) = java.util.Random(seed).let { r -> ShortArray(n) { (r.nextInt(2 * level + 1) - level).toShort() } }

    private class Fake(val says: (Int) -> Who?) : WakeSteps.Full {
        var fed = 0; var started = 0
        override fun fresh() { started++ }
        override fun feed(chunk: ShortArray) = says(fed++)?.let { it to "test" }
    }

    @Test fun `the app's tiny listener gives the numbers of the one that was trained`() {
        val got = ArrayList<Pair<Float, Float>>()
        val e = ear(); val x = sound(16000 * 3 + 240)
        // handed over in uneven pieces, as a microphone may
        var o = 0; var k = 0
        while (o < x.size) { val n = minOf(listOf(1600, 37, 511, 1600)[k++ % 4], x.size - o); e.feed(x.copyOfRange(o, o + n)) { c, m -> got += c to m }; o += n }
        assertEquals(75, got.size)
        for ((i, c, m) in listOf(Triple(0, -13.31f, -10.04f), Triple(1, -15.97f, -14.509f), Triple(10, -34.812f, -29.319f), Triple(25, -44.167f, -41.356f), Triple(40, -34.296f, -28.733f), Triple(55, -26.788f, -16.177f), Triple(74, -44.838f, -38.395f))) {
            assertEquals("Cortana $i", c, got[i].first, .02f); assertEquals("Chief $i", m, got[i].second, .02f)
        }
        val first = got[10]
        e.reset(); got.clear(); e.feed(x) { c, m -> got += c to m }
        assertEquals("starts afresh", first.first, got[10].first, .001f)
    }

    @Test fun `a quiet room and plain noise never reach the full check`() {
        val f = Fake { Who.CHIEF }; val s = WakeSteps(ear(), f, false)
        for (i in 0 until 600) assertNull(s.feed(hiss(1600, 6, i.toLong())))
        for (i in 0 until 100) assertNull(s.feed(ShortArray(1600)))
        for (i in 0 until 300) assertNull(s.feed(hiss(1600, 900, i.toLong())))
        assertEquals(0, f.fed); assertEquals(0L, s.checked); assertEquals(1000L, s.total)
    }

    @Test fun `the file is the right one`() {
        assertTrue(runCatching { TinyEar(ByteArray(100)) }.isFailure)
        assertEquals(33_154, TinyEar.SIZE)
    }
}
