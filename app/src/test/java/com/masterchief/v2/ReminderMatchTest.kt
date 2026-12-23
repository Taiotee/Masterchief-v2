package com.masterchief.v2

import com.masterchief.v2.auto.ReminderMatch
import com.masterchief.v2.auto.ReminderMatch.Entry
import com.masterchief.v2.auto.ReminderMatch.Pick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/** Cancelling a reminder must remove the one meant, every copy of it, and nothing else. Runs on every build. */
class ReminderMatchTest {
    private fun at(d: Int, h: Int, m: Int = 0) = Calendar.getInstance().apply { clear(); set(2026, 11, d, h, m) }.timeInMillis
    private val now = at(23, 9)
    private val claude = Entry(1766480012345, "Ask Claude about the build", at(24, 12), "daily")
    private val bank = Entry(1766480022222, "Call the bank", at(23, 15), "none")
    private val copy = claude.copy(id = 1766480033333)
    private val pills = Entry(1766480044444, "Take medicine", at(24, 12), "daily")
    private fun pick(q: String, vararg l: Entry) = ReminderMatch.pick(l.toList(), q, now)

    private val noonWords = listOf("12:00", "12pm", "12 pm", "12", "noon", "12 noon", "12 o'clock", "12 o’clock", "midday", "at 12", "the 12:00 skill", "12:00 daily",
        "every day at 12:00", "claude", "asking claude", "Ask Claude about the build", "#12345", "#12345 Thu 24 Dec 12:00 — Ask Claude about the build (daily)",
        "2026-12-24 12:00", "2026-12-23 12:00", "reminder for 24 Dec at 12:00", "my noon reminder")

    @Test fun everyWayOfSayingIt() = noonWords.forEach { assertEquals(it, Pick.Hit(listOf(claude.id)), pick(it, claude, bank)) }

    @Test fun copiesGoTogether() = noonWords.forEach { assertEquals(it, Pick.Hit(listOf(claude.id, copy.id)), pick(it, claude, bank, copy)) }

    @Test fun differentOnesAtTheSameTimeAreAskedAbout() {
        assertTrue(pick("noon", claude, bank, pills) is Pick.Several)
        assertEquals(Pick.Hit(listOf(pills.id)), pick("the noon medicine one", claude, bank, pills))
        assertEquals(Pick.Hit(listOf(claude.id, pills.id)), pick("all my 12:00 reminders", claude, bank, pills))
    }

    @Test fun onlyAllMeansAll() {
        assertEquals(3, (pick("all", claude, bank, pills) as Pick.Hit).ids.size)
        assertEquals(3, (pick("all my reminders", claude, bank, pills) as Pick.Hit).ids.size)
        assertEquals(Pick.Hit(listOf(claude.id)), pick("every day 12:00", claude, bank))
    }

    @Test fun afternoonWithoutPm() {
        assertEquals(Pick.Hit(listOf(bank.id)), pick("3 o'clock", claude, bank))
        assertEquals(Pick.Hit(listOf(bank.id)), pick("3pm", claude, bank))
        assertEquals(Pick.None, pick("3am", claude, bank))
        assertEquals(Pick.Hit(listOf(bank.id)), pick("today", claude, bank))
    }

    @Test fun vagueOnlyWhenThereIsOne() {
        assertEquals(Pick.Hit(listOf(bank.id)), pick("it", bank))
        assertEquals(Pick.None, pick("the reminder", claude, bank))
        assertEquals(Pick.None, pick("dentist", claude, bank))
        assertEquals(Pick.None, pick("25 Dec 15:00", bank))
    }
}
