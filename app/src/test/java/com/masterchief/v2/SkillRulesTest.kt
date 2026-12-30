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
        "approve", "Approve.", "I approve", "Approve please", "You have my approval", "It has my approval", "I give you my approval for wind down", "approve wine down", "Approve the wind skill",
    ).forEach { assertEquals(it, Decision.Approve(1), say(it)) }

    @Test fun anythingLessDoesNot() = listOf(
        "Yes", "Okay", "Go ahead", "Do it", "I don't approve it", "Do not approve wind down", "Approve wind down but change the time to 9",
        "Approve wind down?", "Don't activate it", "Should I approve it", "I approve of wind down only on weekdays", "No", "He said approve it",
        "Approve all of them", "Approve the email", "Tell me you approve", "You don't have my approval", "You have my approval if it rains",
        "Turn on the wind down skill", "Approve wind down at 9", "Approve not wind down",
    ).forEach { assertFalse(it, say(it) is Decision.Approve) }

    @Test fun plainYesAsksForTheWord() = assertEquals(Decision.Unclear(1), say("Yes please"))

    @Test fun itMustHaveBeenReadOut() {
        assertEquals(Decision.ReadFirst(2), say("Approve noon report"))
        assertEquals(Decision.ReadFirst(1), say("Approve wind down", read = null, last = false))
        assertEquals("'it' could be something else by now, so it is read out again", Decision.ReadFirst(1), say("Approve it", last = false, lastSaid = "Draft ready."))
        assertEquals(Decision.None, SkillRules.decide("Approve it", all, 1, false, "Draft ready.", other = true))
        assertEquals(Decision.ReadFirst(1), SkillRules.decide("Approve", listOf(wind, on), null, false, "Good morning."))
        assertEquals(Decision.Which, SkillRules.decide("Approve the skill", all, null, false, "Good morning."))
        assertEquals(Decision.ReadFirst(1), say("Turn on the wind down skill", read = null, last = false))
        // the AI told the user what to say: repeating it must not lead nowhere
        assertEquals(Decision.ReadFirst(1), say("approve wind down", read = null, last = false, lastSaid = "Say approve wind down"))
        assertEquals(Decision.Approve(1), say("Approve wind down", last = false, lastSaid = "It's 20 degrees."))
    }

    @Test fun spartansOwnVoiceIsNotApproval() {
        assertFalse(say("approve wind down", lastSaid = "Say approve wind down to switch it on") is Decision.Approve)
        assertFalse("the read-out itself", SkillRules.decide(back, all, 1, true, back) is Decision.Approve)
    }

    /** Whatever Spartan says while it waits, the shortest approval must still work afterwards. */
    @Test fun neverAsksWithTheWordItThenIgnores() {
        for (said in listOf(back, SkillRules.ASK, SkillRules.HOW)) for (w in listOf("Approve", "Approved", "I approve", "Approve it", "Yes, I approve", "Approve wind down"))
            assertEquals("$said / $w", Decision.Approve(1), say(w, lastSaid = said))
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
    }

    @Test fun `only steps that work the screen wait for the unlock`() {
        fun chief(vararg s: String) = SkillRules.screenStep(true, s.toList())
        fun cortana(vararg s: String) = SkillRules.screenStep(false, s.toList())
        // the daily storage analysis, however it was put
        assertNull(chief("Analyze the phone's storage", "Report the biggest space users"))
        assertNull(chief("Run a storage analysis", "Remove duplicates", "Send me a short summary"))
        assertNull(chief("Check how much space WhatsApp videos and other app files take", "Tell me what can be cleaned"))
        assertNull(chief("Find large files and old downloads", "Then notify me of the results"))
        assertNull(chief("Group the biggest files by type"))
        for (s in listOf("Get today's weather forecast", "Search the web for football news", "Check my unread emails", "Read my calendar for tomorrow", "List missed calls and texts",
            "Check WhatsApp notifications", "Check the Bitcoin price", "Turn on night mode", "Look at my spending this week")) { assertNull(s, chief(s)); assertNull(s, cortana(s)) }
        assertNull(cortana("Tell me the weather"))
        // a daily briefing, however it was put, whoever gives it
        for (s in listOf("Give me my daily briefing", "Read out my daily briefing", "Deliver the briefing", "Open the briefing", "Launch the daily briefing", "Play the briefing", "Open the weather",
            "Compile a briefing of today's schedule", "Gather weather, calendar and email", "Combine everything into a short summary", "Speak the summary aloud", "Check the top news headlines",
            "Check the Premier League scores", "Greet me by name", "Check today's date", "Check traffic to work", "Review tasks for the day", "Read it out loud", "Search for football news")) { assertNull(s, chief(s)); assertNull(s, cortana(s)) }
        // email: read by Spartan itself when that account is linked
        val mine = listOf("yahoo", "gmail")
        for (s in listOf("Open Yahoo Mail", "Open the Gmail app and check for unread emails", "Check my Yahoo Mail for new messages", "Go to my inbox", "Open my email", "Log in to Yahoo Mail and read the newest emails",
            "Check email for order confirmations", "Open each unread email", "Scroll through my inbox for anything urgent", "Read each message in my inbox")) {
            assertNull(s, SkillRules.screenStep(true, listOf(s), mine)); assertTrue(s, SkillRules.without(true, listOf(s), mine).isNotEmpty()) }
        for (s in listOf("Open Chrome and check my email", "Open Monzo and check my email", "Open Monzo, then check my email", "Open Outlook", "Open Yahoo Mail and tap the first one", "Check my email and pay the bills"))
            assertEquals(s, SkillRules.screenStep(true, listOf(s), mine))
        assertEquals("not linked", "Open Yahoo Mail", SkillRules.screenStep(true, listOf("Open Yahoo Mail"), listOf("gmail")))
        assertTrue(SkillRules.wantsMailLink("Open Yahoo Mail", listOf("gmail"))); assertTrue(SkillRules.wantsMailLink("Open my email", emptyList()))
        assertFalse(SkillRules.wantsMailLink("Open Yahoo Mail", mine)); assertFalse(SkillRules.wantsMailLink("Open Chrome", emptyList()))
        assertNull(SkillRules.screenStep(true, listOf("Open Yahoo Mail", "Identify any urgent message", "Ignore promotions", "List sender and subject", "Give me a short summary"), mine))
        assertEquals("Identify the message and reply", SkillRules.screenStep(true, listOf("Check my email", "Identify the message and reply"), mine))
        // one step that needs the screen no longer costs the rest
        val day = listOf("Check the weather", "Read my unread emails", "Open Chrome and check the football site", "Tell me all of it")
        assertEquals(listOf(day[0], day[1], day[3]), SkillRules.without(true, day))
        assertEquals("nothing left worth doing", emptyList<String>(), SkillRules.without(true, listOf("Open Chrome and check the scores", "Tell me the results")))
        assertEquals(emptyList<String>(), SkillRules.without(true, listOf("Check my bank balance")))
        // these do need it
        assertEquals("Open the briefing and send it on WhatsApp", chief("Open the briefing and send it on WhatsApp"))
        assertEquals("Send the summary to Ada", chief("Send the summary to Ada"))
        assertEquals("Open Chrome", cortana("Tell me the weather", "Open Chrome"))
        assertEquals("Open the storage settings", chief("Analyze storage", "Open the storage settings"))
        assertEquals("Clear the Instagram cache to free space", chief("Clear the Instagram cache to free space"))
        assertEquals("Send Ada a message", cortana("Send Ada a message"))
        assertEquals("Check my bank balance", chief("Check my bank balance"))
        for (s in listOf("Post the picture", "Order food from the news stand", "Pay the electricity bill", "Play my morning playlist", "Open my email")) assertEquals(s, chief(s))
    }

    @Test fun aBriefingIsReadOut() {
        assertTrue(SkillRules.aloud("Daily briefing", listOf("Check the weather", "Compile a summary")))
        assertTrue(SkillRules.aloud("Morning", listOf("Get the news", "Read it out")))
        assertTrue(SkillRules.aloud("Morning", listOf("Get the news", "Then speak the results")))
        assertTrue(SkillRules.aloud("Midday", listOf("Check my emails and verbalise the important ones")))
        assertTrue(SkillRules.aloud("Daily brief", listOf("Get the weather")))
        assertTrue(SkillRules.aloud("Midday", listOf("Search the news", "Search crypto", "Write a news summary")))
        assertTrue(SkillRules.aloud("Daily briefing", listOf("Check my emails, but don't read promotional ones", "Do not say anything without a source", "If markets are quiet, mention it")))
        assertFalse(SkillRules.aloud("Phone check", listOf("Give me a brief look at the storage")))
        assertFalse(SkillRules.aloud("Daily storage analysis", listOf("Check the storage", "Report what can be cleaned")))
        assertFalse(SkillRules.aloud("Email check", listOf("Read my emails", "Tell me about urgent ones")))
        assertTrue(SkillRules.evenOnSilent("General news", listOf("Search the web for today's top stories", "Read it out")))
        assertTrue(SkillRules.evenOnSilent("Morning briefing", listOf("Check the weather")))
        assertFalse(SkillRules.evenOnSilent("Email check", listOf("Read my emails out loud")))
        assertFalse(SkillRules.aloud("Daily briefing", listOf("Check the weather", "Notify me silently")))
        assertFalse(SkillRules.aloud("Daily briefing", listOf("Check the weather, but don't read it aloud")))
    }

    @Test fun oneMissingPartIsNotAFailure() {
        assertEquals(SkillRules.Outcome.PARTLY, SkillRules.outcome("PARTLY. Good morning. The crypto news is missing."))
        assertEquals(SkillRules.Outcome.FAILED, SkillRules.outcome("FAILED — nothing could be reached"))
    }
}
