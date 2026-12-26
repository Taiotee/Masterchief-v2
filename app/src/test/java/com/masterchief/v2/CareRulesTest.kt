package com.masterchief.v2

import com.masterchief.v2.memory.CareRules
import com.masterchief.v2.memory.CareRules.End
import com.masterchief.v2.memory.CareRules.Fact
import com.masterchief.v2.memory.CareRules.Said
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/** Cortana may be warm, but never a nag, never nosy, and never makes things up. */
class CareRulesTest {
    private val h = 3_600_000L
    private val now = 1_000_000L * h
    private fun said(hoursAgo: Long, end: End) = Said(hoursAgo, now - hoursAgo * h, "x", "x", "x", end)

    @Test fun howOften() {
        assertTrue(CareRules.mayTalk(emptyList(), "balanced", now, 0))
        assertFalse("once a day", CareRules.mayTalk(listOf(said(10, End.ANSWERED)), "balanced", now, 0))
        assertTrue(CareRules.mayTalk(listOf(said(21, End.ANSWERED)), "balanced", now, 0))
        assertTrue("More", CareRules.mayTalk(listOf(said(8, End.ANSWERED)), "chatty", now, 0))
        assertFalse("Urgent only", CareRules.mayTalk(emptyList(), "urgent", now, 0))
        assertFalse("just after an alert", CareRules.mayTalk(emptyList(), "balanced", now, now - 10 * 60_000L))
        val cold = listOf(said(80, End.WAITING), said(55, End.UNWANTED), said(30, End.IGNORED))
        assertFalse("ignored: she holds back", CareRules.mayTalk(cold, "balanced", now, 0))
        assertTrue("an answer brings her back", CareRules.mayTalk(cold + said(21, End.ANSWERED), "balanced", now, 0))
    }

    @Test fun leftAlone() {
        for (t in listOf("Your blood test results are ready", "Debit alert: £45.20", "Loan repayment overdue", "Clinic appointment moved", "You matched on Tinder")) assertTrue(t, CareRules.tender(t))
        for (t in listOf("Your tickets for Saturday", "NPUK Paper A – April Exam", "Parcel out for delivery")) assertFalse(t, CareRules.tender(t))
        for (t in listOf("50% off everything", "Your verification code", "LaLekside is live now")) assertTrue(t, CareRules.junk(t))
        assertTrue(CareRules.mail("From: Odeon · Subject: Your booking is confirmed")); assertTrue(CareRules.mail("From: HR · Subject: Interview on Tuesday"))
        assertFalse(CareRules.mail("From: Shop · Subject: 20% off your next booking")); assertFalse(CareRules.mail("From: Ada · Subject: hey")); assertFalse(CareRules.mail("From: NHS · Subject: Appointment at the clinic"))
        assertTrue(CareRules.banned("The exam in April", listOf("exam"))); assertFalse(CareRules.banned("The land in GRA", listOf("exam")))
    }

    @Test fun searchesGiveNothingAway() {
        val f = listOf(Fact("F1", "WhatsApp", "Ada: we are going through a hard time with dad", private = true), Fact("F2", "your calendar", "Dinner at Nandos Eagles Meadow Wrexham"))
        assertEquals("Nandos Eagles Meadow Wrexham opening times", CareRules.search("Nandos Eagles Meadow Wrexham opening times", f))
        assertNull(CareRules.search("going through a hard time with dad advice", f))
        for (q in listOf("ada@mail.com", "call 07700900123", "is my loan overdue", "x", "a".repeat(95))) assertNull(q, CareRules.search(q, f))
    }

    @Test fun nothingInvented() {
        val given = "Doors 19:00. Film runs 151 minutes. Open until 7pm. Two tickets."
        assertEquals(emptyList<Int>(), CareRules.invented("Hope it earned those 2 seats. It's 151 minutes, and they're open until 7pm.", given))
        assertEquals(emptyList<Int>(), CareRules.invented("Doors at 7pm. How was it?", "Doors 19:00"))
        assertEquals(listOf(9), CareRules.invented("They're open until 9pm.", given))
        assertEquals(listOf(12), CareRules.invented("It costs £12.", given))
    }

    @Test fun saysHowSheKnows() {
        val f = listOf(Fact("F1", "your calendar", "a"), Fact("F2", "what you told me", "b"), Fact("F3", "your calendar", "c"))
        assertEquals("your calendar and what you told me", CareRules.how(listOf("F1", "F2", "F3"), f))
        assertNull("not one she was given", CareRules.how(listOf("F9"), f)); assertNull(CareRules.how(emptyList(), f))
    }

    @Test fun comingBackToThings() {
        val t = LocalDateTime.of(2026, 12, 27, 10, 0)
        val l = CareRules.later(1, "How the interview went", "your calendar", "2026-12-28 15:30", "", t, emptyList(), emptyList())!!
        assertEquals(LocalDateTime.of(2026, 12, 28, 15, 30), l.at)
        assertTrue(CareRules.due(listOf(l), t).isEmpty()); assertEquals(1, CareRules.due(listOf(l), t.plusDays(1).plusHours(6)).size)
        assertTrue(CareRules.due(listOf(l), t.plusDays(3)).isEmpty()); assertEquals(1, CareRules.over(listOf(l), t.plusDays(3)).size)
        assertNull("past", CareRules.later(2, "How the interview went", "x", "2026-12-20", "", t, emptyList(), emptyList()))
        assertNull("twice", CareRules.later(2, "how did the interview go, went well?", "x", "2026-12-28", "", t, listOf(l.copy(about = "interview went well")), emptyList()))
        assertNull("not wanted", CareRules.later(2, "How the interview went", "x", "2026-12-28", "", t, emptyList(), listOf("interview")))
        assertNull("no source", CareRules.later(2, "How the interview went", "", "2026-12-28", "", t, emptyList(), emptyList()))
        assertNotNull(CareRules.time("2026-12-28T15:30:00")); assertNull(CareRules.time("tomorrow"))
        assertNull(CareRules.message("ok")); assertEquals("How did it go, then?", CareRules.message("**How did it go, then?**"))
    }
}
