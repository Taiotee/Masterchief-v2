package com.masterchief.v2

import com.masterchief.v2.net.NetRules
import com.masterchief.v2.net.NetRules.Level
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The internet check must blame the right thing, and live conversation may only cut sound on a bad connection. */
class NetRulesTest {
    @Test fun levels() {
        assertEquals(Level.GOOD, NetRules.level(true, 180, 0, 3, 2500, 9000))
        assertEquals(Level.GOOD, NetRules.level(true, 180, 0, 3))
        assertEquals(Level.SLOW, NetRules.level(true, 800, 0, 3))
        assertEquals(Level.SLOW, NetRules.level(true, 200, 1, 3))
        assertEquals("can't carry a live voice", Level.WEAK, NetRules.level(true, 200, 0, 3, 200, 5000))
        assertEquals(Level.WEAK, NetRules.level(true, 2500, 0, 3))
        assertEquals(Level.WEAK, NetRules.level(true, 300, 2, 3))
        assertEquals("connected, but nothing gets through", Level.NONE, NetRules.level(true, null, 3, 3))
        assertEquals(Level.NONE, NetRules.level(false, null, 0, 0))
    }

    @Test fun lighterSoundOnlyWhenBad() {
        listOf(Level.GOOD, Level.SLOW, Level.UNKNOWN, Level.NONE).forEach { assertFalse("$it", NetRules.light(it, 0)) }
        assertTrue(NetRules.light(Level.WEAK, 10_000))
        assertFalse("an old reading doesn't count", NetRules.light(Level.WEAK, 5 * 60_000))
    }

    @Test fun nothingIsSkippedOnAGoodConnection() {
        for (waiting in 0..10) for (n in 0L..3L) for (loud in listOf(true, false)) assertTrue(NetRules.send(waiting, loud, n))
        assertTrue("speech goes first", NetRules.send(30, true, 1))
        assertEquals(5, (0L until 10L).count { NetRules.send(30, false, it) })
        assertFalse(NetRules.send(100, true, 0))
    }

    @Test fun itWaitsLongerForALateAnswer() {
        assertEquals(6_000L, NetRules.patience(6_000, true, Level.GOOD))
        assertEquals(6_000L, NetRules.patience(6_000, false, Level.WEAK))
        assertEquals(20_000L, NetRules.patience(6_000, true, Level.WEAK))
        assertEquals(30_000L, NetRules.patience(30_000, true, Level.WEAK))
    }

    @Test fun whoseFault() {
        listOf("sent ping but didn't receive pong within 15000ms (after 0 successful ping/pongs)", "Unable to resolve host \"x\"", "timeout", "Software caused connection abort", "Connection reset")
            .forEach { assertTrue(it, NetRules.isNetwork(it)) }
        listOf("1011 RESOURCE_EXHAUSTED quota", "1007 Request contains an invalid argument", "HTTP 429 Too Many Requests", "1008 model not found").forEach { assertFalse(it, NetRules.isNetwork(it)) }
        assertEquals("", NetRules.blame(Level.GOOD))
        assertTrue(NetRules.blame(Level.WEAK).contains("not Spartan"))
    }

    @Test fun askingForIt() {
        listOf("Check my internet", "How's my connection?", "Is my internet slow", "Test my internet speed please", "speed test", "Cortana, how is my network", "check the wifi signal")
            .forEach { assertTrue(it, NetRules.asks(it)) }
        listOf("Turn on wifi", "Search the internet for shoes", "Tell Ada my internet is bad", "What is the internet", "check my messages", "Is my internet provider MTN").forEach { assertFalse(it, NetRules.asks(it)) }
    }

    @Test fun halvingKeepsTheSound() {
        val flat = NetRules.halve(ShortArray(800) { 1000 }, 800, 1000)
        assertEquals(400, flat.size)
        assertTrue(flat.all { it.toInt() == 1000 })
        val loud = NetRules.halve(ShortArray(800) { Short.MAX_VALUE }, 800, Short.MAX_VALUE)
        assertTrue("no overflow", loud.all { it == Short.MAX_VALUE })
        val tone = ShortArray(800) { (10000 * Math.sin(2 * Math.PI * 500 * it / 16000)).toInt().toShort() }
        assertTrue(NetRules.halve(tone, 800, 0).maxOf { it.toInt() } > 9000)
    }
}
