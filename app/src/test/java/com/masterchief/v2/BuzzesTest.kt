package com.masterchief.v2

import com.masterchief.v2.auto.Buzzes
import com.masterchief.v2.auto.Buzzes.Beat
import com.masterchief.v2.auto.Buzzes.Kind
import com.masterchief.v2.auto.Buzzes.Note
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Each thing that comes in has its own buzz, and noise has none. */
class BuzzesTest {
    @Test fun whatBuzzes() {
        assertEquals(Kind.MESSAGE, Buzzes.kind(Note("Ada", "Are you coming?", reply = true)))
        assertEquals("a friend writing about money", Kind.MESSAGE, Buzzes.kind(Note("Ada", "I got the deposit back, 50 pounds", reply = true, sms = true, money = true)))
        assertEquals("a friend writing about a sale", Kind.MESSAGE, Buzzes.kind(Note("Ada", "The sale ends today", reply = true, promo = true)))
        assertEquals(Kind.MONEY, Buzzes.kind(Note("MYBANK", "Payment of £20 from your account ending 1234", reply = true, sms = true, money = true)))
        assertEquals(Kind.MONEY, Buzzes.kind(Note("My Bank", "Card payment declined", reply = false, money = true)))
        assertEquals(Kind.MISSED, Buzzes.kind(Note("Missed call", "Ada", reply = false))); assertEquals(Kind.MISSED, Buzzes.kind(Note("Ada", "2 missed voice calls", reply = true)))
        assertEquals(Kind.MISSED, Buzzes.kind(Note("Ada", "09:12", reply = false, missedCall = true)))
        assertEquals("only mentions one", Kind.MESSAGE, Buzzes.kind(Note("Ada", "Sorry, just a missed call from me", reply = true)))
    }

    @Test fun whatDoesnt() {
        for (n in listOf(
            Note("Shop", "50% off everything", reply = false, promo = true), Note("SHOP", "Sale now on", reply = true, sms = true, promo = true),
            Note("Shop", "Cashback on every payment", reply = false, promo = true, money = true), Note("Ada", "Invoice attached", reply = true, email = true, money = true),
            Note("Game", "Your energy is full", reply = false), Note("Ada", "Hello", reply = true, blocked = true),
        )) assertEquals(n.text, null, Buzzes.kind(n))
    }

    @Test fun busyChats() {
        val f = Buzzes.Flow(); val m = 60_000L
        assertTrue(f.ok("group", "a", true, 0)); assertFalse(f.ok("group", "b", true, 2 * m)); assertTrue(f.ok("group", "c", true, 6 * m))
        assertTrue(f.ok("ada", "a", false, 0)); assertFalse("the next line of the same thought", f.ok("ada", "b", false, 5_000)); assertTrue(f.ok("ada", "c", false, 30_000))
        assertFalse("shown again, not new", f.ok("ada", "c", false, 5 * m)); assertTrue("someone else", f.ok("tom", "a", false, 5_000))
    }

    @Test fun everyKindFeelsDifferent() {
        val usual = Kind.entries.map { it.usual }
        assertEquals(usual.size, usual.toSet().size)
        for (b in Beat.entries) if (b != Beat.OFF) { assertEquals(0L, b.ms.first()); assertEquals("ends with a buzz", 0, b.ms.size % 2) }
        var b = Beat.TWO_QUICK; val others = usual - b; val seen = ArrayList<Beat>()
        repeat(4) { b = Buzzes.next(b, others); seen += b }
        assertEquals("round and back, through Off", listOf(Beat.FOUR_QUICK, Beat.OFF, Beat.TWO_LONG, Beat.TWO_QUICK), seen)
        assertEquals("several may be off", Beat.OFF, Buzzes.next(Beat.FOUR_QUICK, others + Beat.OFF))
        assertEquals(Beat.OFF, Buzzes.parse("OFF")); assertEquals(null, Buzzes.parse(null))
    }
}
