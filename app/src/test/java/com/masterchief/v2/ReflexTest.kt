package com.masterchief.v2

import com.masterchief.v2.local.Reflex
import com.masterchief.v2.local.Reflex.Ask
import com.masterchief.v2.local.Reflex.Do
import com.masterchief.v2.local.Reflex.Hint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class ReflexTest {
    /** Friday, half past two in the afternoon. */
    private val now = LocalDateTime.of(2026, 12, 25, 14, 30)
    private val apps = listOf("Chrome", "WhatsApp", "WhatsApp Business", "YouTube", "My Files", "Google Maps", "Clock", "Samsung Notes", "Color Notes", "Spartan OS")
    private fun p(s: String) = Reflex.parse(s, now) { apps }
    private fun ask(s: String) = p(s) as? Ask ?: throw AssertionError("$s → ${p(s)}")

    @Test fun `opens the app that was named`() {
        for (s in listOf("Open Chrome", "Hey Cortana, can you please open Chrome for me?", "launch the chrome app", "Chief, open Chrome now."))
            assertEquals(s, Do("open_app", mapOf("name" to "Chrome")), p(s))
        assertEquals("WhatsApp", (p("open whats app") as Do).args["name"])
        assertEquals("YouTube", (p("open you tube") as Do).args["name"])
        assertEquals("My Files", (p("open my files") as Do).args["name"])
        assertEquals(Do("open_app", mapOf("name" to "Google Maps"), instant = false), p("open maps"))
        assertEquals("Spartan OS", (p("open spartan os") as Do).args["name"])
    }

    @Test fun `anything more than one clear command is left to the AI`() {
        for (s in listOf("open Chrome and go to bbc.com", "open the last email", "message Ada", "send Ada a text", "what's the time in Tokyo",
            "delete my photos", "pay the bill", "turn off my phone", "what should I do about my battery draining", "start recording", "go to sleep", "approve it", "yes", "buy a timer"))
            p(s).let { assertTrue("$s → $it", it == null || it is Hint) }
        assertTrue(p("open notes") is Hint)       // two apps fit
        assertNull(p("start the car"))
    }

    @Test fun `switches and questions`() {
        assertEquals(Do("do_not_disturb", mapOf("on" to "true")), p("turn on do not disturb"))
        assertEquals(Do("do_not_disturb", mapOf("on" to "false")), p("Do not disturb off"))
        assertEquals(Do("run_routine", mapOf("name" to "night")), p("Night mode"))
        assertEquals(Do("run_routine", mapOf("name" to "drive")), p("switch to driving mode"))
        assertEquals(Do("run_routine", mapOf("name" to "normal")), p("turn off night mode"))
        assertEquals("40", (p("set the brightness to 40%") as Do).args["level"])
        assertEquals("40", (p("brightness forty percent") as Do).args["level"])
        assertEquals("100", (p("set brightness to maximum") as Do).args["level"])
        assertEquals("auto", (p("set my screen brightness to automatic") as Do).args["level"])
        assertNull(p("set brightness to 400"))
        assertEquals("time", (p("What time is it?") as Do).tool)
        assertEquals("date", (p("what's today's date") as Do).tool)
        assertEquals("battery", (p("how much battery do I have left") as Do).tool)
        assertEquals("help", (p("What can you do without internet?") as Do).tool)
        assertEquals("get_text_messages", (p("read my latest text") as Do).tool)
        assertEquals("get_notifications", (p("any new messages?") as Do).tool)
        assertEquals("get_call_log", (p("who called me") as Do).tool)
        assertEquals("list_reminders", (p("what are my reminders") as Do).tool)
        assertEquals("get_calendar", (p("what's on my calendar today") as Do).tool)
        assertEquals(Do("cancel_reminder", mapOf("which" to "dentist"), false), p("cancel the dentist reminder"))
        assertTrue(p("cancel all my reminders") is Hint || p("cancel all my reminders") == null)
        assertTrue(p("cancel every reminder") is Hint)
    }

    @Test fun `reminders are read back before they are saved`() {
        fun check(s: String, text: String, at: String, repeat: String = "none") = ask(s).let {
            assertEquals(s, "set_reminder", it.tool); assertEquals(s, text, it.args["text"]); assertEquals(s, at, it.args["when"]); assertEquals(s, repeat, it.args["repeat"])
            assertTrue(it.question.endsWith("?"))
        }
        check("Remind me to call mum tomorrow at 9 am", "Call mum", "2026-12-26 09:00")
        check("remind me to call mum tomorrow at nine", "Call mum", "2026-12-26 09:00")
        check("remind me tomorrow at 9 to call mum", "Call mum", "2026-12-26 09:00")
        check("remind me to take 2 pills at 8", "Take 2 pills", "2026-12-25 20:00")
        check("remind me to take my medicine at half past three", "Take my medicine", "2026-12-25 15:30")
        check("remind me to leave at quarter to five", "Leave", "2026-12-25 16:45")
        check("remind me about the meeting on Monday at 10:15", "The meeting", "2026-12-28 10:15")
        check("remind me to pay rent at 1 p.m.", "Pay rent", "2026-12-26 13:00")
        check("remind me in 20 minutes to check the oven", "Check the oven", "in 20 minutes")
        check("remind me to check the oven in half an hour", "Check the oven", "in 30 minutes")
        check("remind me to stretch every day at 7 am", "Stretch", "2026-12-26 07:00", "daily")
        check("remind me to clock in every weekday at 8:45", "Clock in", "2026-12-28 08:45", "weekdays")
        check("remind me to call Ada tonight at 8", "Call Ada", "2026-12-25 20:00")
        assertEquals("Remind you: “call mum”, tomorrow at 9:00 am. Shall I save it?", ask("remind me to call mum tomorrow at 9").question)
        for (s in listOf("remind me to call mum", "remind me", "remind me to call mum tomorrow", "remind me to call mum today at 9 am", "remind me to buy 6 eggs"))
            assertTrue(s, p(s) is Hint)
    }

    @Test fun `a reminder called urgent is marked urgent`() {
        for (t in listOf("remind me to call the bank tomorrow at 9 am, it's urgent", "Remind me to call the bank tomorrow at 9 am. It\u2019s very urgent.",
            "set an urgent reminder to call the bank tomorrow at 9 am", "remind me to call the bank tomorrow at 9 am and make it urgent")) ask(t).let {
            assertEquals(t, mapOf("text" to "Call the bank", "when" to "2026-12-26 09:00", "repeat" to "none", "urgent" to "true"), it.args)
            assertTrue(it.question, "marked urgent" in it.question)
        }
        assertNull(ask("remind me to call the bank tomorrow at 9 am").args["urgent"])
        ask("remind me to ring urgent care tomorrow at 9 am").let { assertEquals("Ring urgent care", it.args["text"]); assertNull(it.args["urgent"]) }
    }

    @Test fun `alarms and timers`() {
        assertEquals(mapOf("time" to "06:30"), ask("set an alarm for 6:30").args)
        assertEquals(mapOf("time" to "06:00"), ask("wake me up at six tomorrow").args)
        assertEquals("Alarm tomorrow at 6:00 am. Shall I set it?", ask("wake me up at 6").question)
        assertEquals(mapOf("time" to "17:00"), ask("set alarm for 5 pm").args)
        assertEquals(mapOf("time" to "14:50"), ask("wake me in 20 minutes").args)
        assertTrue(p("set an alarm for Monday at 6") is Hint)
        assertTrue(p("set an alarm") is Hint)
        assertEquals("in 10 minutes", ask("set a timer for 10 minutes").args["when"])
        assertEquals("in 5 minutes", ask("five minute timer").args["when"])
        assertEquals("in 60 minutes", ask("start a timer for an hour").args["when"])
    }

    @Test fun `answers to the read back`() {
        for (s in listOf("yes", "Yes, please.", "okay", "yes save it", "go ahead", "Do it.")) assertEquals(s, true, Reflex.yesNo(s))
        for (s in listOf("no", "No, thanks", "cancel that", "never mind", "don't")) assertEquals(s, false, Reflex.yesNo(s))
        for (s in listOf("yes but make it ten", "no make it nine", "what", "open Chrome")) assertNull(s, Reflex.yesNo(s))
    }

    @Test fun `knows when it got it wrong`() {
        for (s in listOf("That's wrong", "no, not that one", "wrong app", "That's not what I asked for", "I didn't ask for that")) assertTrue(s, Reflex.saysWrong(s))
        for (s in listOf("no", "stop", "what's wrong with my phone", "open WhatsApp")) assertFalse(s, Reflex.saysWrong(s))
    }

    @Test fun `results are put in plain words`() {
        assertEquals("Your latest notifications:\nWhatsApp: Ada — hi (Fri 25 Dec 14:02)",
            Reflex.plain("get_notifications", "[Fri 25 Dec 14:02] WhatsApp: Ada — hi {ref 12 · can reply}\n[Fri 25 Dec 13:00] Temu: Sale — now (dismissed)"))
        assertEquals("Reminder set: Sat 26 Dec 09:00 — Call mum", Reflex.plain("set_reminder", "Reminder set: #12345 Sat 26 Dec 09:00 — Call mum"))
        assertTrue(Reflex.failed("NO ACCESS: brightness control is off"))
        assertFalse(Reflex.failed("Do Not Disturb off."))
    }
}
