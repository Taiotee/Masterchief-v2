package com.masterchief.v2

import com.masterchief.v2.drive.RideRules
import com.masterchief.v2.drive.RideRules.P
import com.masterchief.v2.drive.RideRules.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A car and a bus must not be mixed up, and the car is where it stopped, not where the user walked to. */
class RideRulesTest {
    private val m = 1 / 111_195.0      // a metre north
    /** One fix every 8 s: (speed, how many of them). */
    private fun ride(vararg legs: Pair<Double, Int>): List<P> {
        var t = 0L; var y = 0.0; val out = mutableListOf<P>()
        for ((v, n) in legs) repeat(n) { out += P(t, 50 + y * m, 0.0, v); t += 8000; y += v * 8 }
        return out
    }

    @Test fun whereItStopped() {
        val r = ride(12.0 to 60, 3.5 to 4, 0.2 to 4, 1.4 to 20)      // parks, sits half a minute, walks off 220 m
        val s = RideRules.stop(r)!!
        assertEquals((60 * 96 + 4 * 28).toDouble(), RideRules.meters(50.0, 0.0, s.lat, s.lon), 5.0); assertEquals(64 * 8000L, s.t)
        assertEquals(26 * 8000L, RideRules.still(r, r.last().t + 2 * 8000L))
        assertNull("only a walk", RideRules.stop(ride(1.4 to 100))); assertEquals(0L, RideRules.still(ride(1.4 to 100), 9_999_999))
        val gone = ride(12.0 to 60); assertEquals("signal lost under ground", gone.last().lat, RideRules.stop(gone)!!.lat, 1e-9)
    }

    @Test fun parkedOrPausing() {
        assertTrue("got out and walked", RideRules.settled(25_000, 20)); assertTrue("sat there three minutes", RideRules.settled(180_000, 0))
        assertTrue("waiting for someone", !RideRules.settled(120_000, 0)); assertTrue("reached for the phone", !RideRules.settled(60_000, 5))
        assertTrue("shaken about while driving", !RideRules.settled(3_000, 60))
        val r = ride(12.0 to 10, 0.0 to 5); assertEquals(9 * 8000L, RideRules.drove(r)); assertEquals(0L, RideRules.drove(ride(1.4 to 50)))
    }

    @Test fun haltsOnTheWay() {
        val r = ride(12.0 to 3, 0.0 to 3, 12.0 to 20, 0.0 to 3, 12.0 to 20, 0.0 to 1, 12.0 to 20, 0.0 to 4, 12.0 to 20, 0.1 to 20)
        assertEquals("not the start, a blink or the end", 2, RideRules.halts(r).size)
        assertEquals(6, RideRules.moving(r).size); assertTrue(RideRules.moving(r).all { RideRules.meters(50.0, 0.0, it.lat, it.lon) > RideRules.PRIVATE })
        assertTrue(RideRules.halts(ride(12.0 to 60)).isEmpty())
    }

    @Test fun carOrNot() {
        fun b(s: String) = s.map { it == '1' }
        assertEquals("traffic lights, then a car park", Verdict.CAR, RideRules.verdict(b("0100"), b("000000"), true, false))
        assertEquals("one light beside a bus stop", Verdict.CAR, RideRules.verdict(b("1"), b("000000"), true, false))
        assertEquals("a clear road", Verdict.CAR, RideRules.verdict(b(""), b("000"), true, false))
        assertEquals("a bus past a car park", Verdict.PUBLIC, RideRules.verdict(b("11011"), b("000000"), true, false))
        assertEquals("park and ride", Verdict.PUBLIC, RideRules.verdict(b("10"), b("000000"), true, true))
        assertEquals("parked by the bus stop of the shops", Verdict.CAR, RideRules.verdict(b("000"), b("000000"), true, true))
        assertEquals("a train to a station car park", Verdict.PUBLIC, RideRules.verdict(b("00"), b("111101"), true, false))
        assertEquals("a road that crosses a railway", Verdict.CAR, RideRules.verdict(b("00"), b("010000"), true, false))
        assertEquals("a street", Verdict.CAR, RideRules.verdict(b("000"), b("000"), false, false))
        assertEquals("off at a bus stop", Verdict.UNSURE, RideRules.verdict(b(""), b("000"), false, true))
    }

    @Test fun insideTheCarPark() {
        val box = listOf(50.0 to 0.0, 50.0 + 200 * m to 0.0, 50.0 + 200 * m to 0.003, 50.0 to 0.003, 50.0 to 0.0)
        assertEquals("the middle of a big one", 0.0, RideRules.distance(50.0 + 100 * m, 0.0015, box), 0.0)
        assertEquals(30.0, RideRules.distance(50.0 - 30 * m, 0.0015, box), 0.5)
        assertEquals("a road isn't an area", 100.0, RideRules.distance(50.0 + 100 * m, 0.0015, box.dropLast(1).take(2) + listOf(50.0 + 200 * m to 0.003)), 1.0)
    }

    @Test fun outOfTheCarForAWhile() {
        assertTrue(RideRules.out(120_000, 15)); assertFalse("sitting in it", RideRules.out(120_000, 3)); assertFalse("only just out", RideRules.out(60_000, 40))
    }
}
