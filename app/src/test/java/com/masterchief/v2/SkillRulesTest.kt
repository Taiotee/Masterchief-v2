package com.masterchief.v2

import com.masterchief.v2.skills.SkillRules
import com.masterchief.v2.skills.SkillRules.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/** A skill may only be switched on by the user's own clear approval, and must run at its time. Runs on every build. */
class SkillRulesTest {
    private val wind = SkillRules.Item(1, "Wind Down", "time for bed", false)
    private val noon = SkillRules.Item(2, "Noon Report", "noon report", false)
    private val on = SkillRules.Item(3, "Gym", "gym time", true)
    private val all = listOf(wind, noon, on)
    private val back = SkillRules.readBack("Wind Down", "time for bed", listOf("Dim the screen", "Turn on Do Not Disturb"), "every day at 22:00")
    private fun say(t: String, read: Long? = 1, last: Boolean = true, lastSaid: String = back) = SkillRules.decide(t, all, read, last, lastSaid)

    @Test fun clearApprovalSwitchesItOn() = listOf(
        "Approve Wind Down", "I approve it.", "Yes, I approve", "Approved", "Okay Cortana, approve the wind down skill please",
        "I approve the skill called Wind Down", "Activate winddown", "Yes, approve it", "I authorise it", "approve time for bed",
    ).forEach { assertEquals(it, Decision.Approve(1), say(it)) }

    @Test fun anythingLessDoesNot() = listOf(
        "Yes", "Okay", "Go ahead", "Do it", "I don't approve it", "Do not approve wind down", "Approve wind down but change the time to 9",
        "Approve wind down?", "Don't activate it", "Should I approve it", "I approve of wind down only on weekdays", "No", "He said approve it",
        "Approve all of them", "Approve the email", "Tell me you approve", "approve",
    ).forEach { assertFalse(it, say(it) is Decision.Approve) }

    @Test fun plainYesAsksForTheWord() = assertEquals(Decision.Unclear(1), say("Yes please"))

    @Test fun itMustHaveBeenReadOut() {
        assertEquals(Decision.ReadFirst(2), say("Approve noon report"))
        assertEquals(Decision.ReadFirst(1), say("Approve wind down", read = null, last = false))
        assertEquals("'it' could be something else by now", Decision.None, say("Approve it", last = false, lastSaid = "Draft ready."))
        assertEquals(Decision.Approve(1), say("Approve wind down", last = false, lastSaid = "It's 20 degrees."))
    }

    @Test fun spartansOwnVoiceIsNotApproval() {
        assertFalse(say("approve wind down", lastSaid = "Say approve wind down to switch it on") is Decision.Approve)
        assertFalse("the read-out itself", SkillRules.decide(back, all, 1, true, back) is Decision.Approve)
    }

    @Test fun otherTalkIsLeftAlone() {
        assertEquals(Decision.None, say("Activate night mode", read = null, last = false))
        assertEquals(Decision.None, say("What's the weather", read = 1))
        assertEquals(Decision.None, say("Yes", read = 1, last = false))
        assertEquals(Decision.AlreadyOn(3), say("Approve gym"))
    }

    private fun at(y: Int, mo: Int, d: Int, h: Int, m: Int) = Calendar.getInstance().apply { clear(); set(y, mo - 1, d, h, m) }.timeInMillis

    @Test fun nextRunTimes() {   // Wed 23 Dec 2026
        assertEquals(at(2026, 12, 23, 12, 0), SkillRules.nextRun("12:00", null, null, at(2026, 12, 23, 11, 59)))
        assertEquals(at(2026, 12, 24, 12, 0), SkillRules.nextRun("12:00", "daily", null, at(2026, 12, 23, 12, 0)))
        assertEquals(at(2026, 12, 28, 7, 0), SkillRules.nextRun("07:00", "mon-fri", null, at(2026, 12, 25, 8, 0)))
        assertEquals(at(2026, 12, 26, 9, 0), SkillRules.nextRun("09:00", "weekends", null, at(2026, 12, 23, 8, 0)))
        assertEquals(at(2026, 12, 28, 9, 0), SkillRules.nextRun("09:00", "Monday to Friday", null, at(2026, 12, 25, 10, 0)))
        assertEquals(at(2026, 12, 30, 9, 0), SkillRules.nextRun("09:00", "wed", null, at(2026, 12, 23, 9, 0)))
        assertEquals(at(2026, 12, 31, 12, 0), SkillRules.nextRun("12:00", null, "2026-12-31", at(2026, 12, 23, 9, 0)))
        assertNull(SkillRules.nextRun("12:00", null, "2026-12-01", at(2026, 12, 23, 9, 0)))
        assertNull(SkillRules.nextRun("12:00", "someday", null, at(2026, 12, 23, 9, 0)))
        assertNull(SkillRules.nextRun("25:00", null, null, at(2026, 12, 23, 9, 0)))
    }

    @Test fun onlyAClearDoneCounts() {
        assertEquals(SkillRules.Outcome.DONE, SkillRules.outcome("**DONE.** Sent."))
        assertEquals(SkillRules.Outcome.FAILED, SkillRules.outcome("FAILED: no signal"))
        assertEquals(SkillRules.Outcome.FAILED, SkillRules.outcome("⚠ The model can't use phone tools"))
        assertEquals(SkillRules.Outcome.UNKNOWN, SkillRules.outcome("I had a look at it"))
        assertTrue(SkillRules.needsScreen(false, listOf("Open Chrome")))
        assertFalse(SkillRules.needsScreen(false, listOf("Tell me the weather")))
    }
}
