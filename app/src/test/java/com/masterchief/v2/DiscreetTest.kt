package com.masterchief.v2

import com.masterchief.v2.voice.Discreet
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** On a silent phone private answers stay on the screen, and everything else is still answered out loud. */
class DiscreetTest {
    private val list = "Ada asked whether you're coming on Saturday, and Tom sent the address for the party."

    @Test fun privateThings() {
        assertTrue(Discreet.hide("what's my balance", "Your account balance is £1,204.50."))
        assertTrue(Discreet.hide("how much did I spend", "You've spent 82 pounds this week, mostly on food."))
        assertTrue(Discreet.hide("what's the code", "Your login code is 482913."))
        assertTrue(Discreet.hide("read my messages", list)); assertTrue(Discreet.hide("what did Ada say on WhatsApp", list)); assertTrue(Discreet.hide("any new emails?", list))
        assertTrue("a code in the news briefing too", Discreet.hide("brief me", "Your bank sent the passcode 4821."))
    }

    @Test fun everythingElseIsSpoken() {
        assertFalse(Discreet.hide("what's the weather", "Rain until four, then dry, about 9 degrees."))
        assertFalse(Discreet.hide("bitcoin price", "Bitcoin is at $91,200, up two percent today."))
        assertFalse(Discreet.hide("any new messages?", "No new messages.")); assertFalse(Discreet.hide("send a message to Ada saying I'm late", "Message to Ada: I'm running late. Shall I send it?"))
        assertFalse(Discreet.hide("what's the news", "The government said it will spend £2 billion on hospitals from public accounts."))
        assertFalse(Discreet.hide("morning briefing", "Two messages came in. Your account was debited £20."))
        assertFalse(Discreet.hide("what's the postcode of the museum", "The museum is on Queen Street, open until 5."))
    }

    @Test fun whenTheyAskToHearIt() {
        for (t in listOf("read it out", "read it out loud: what's my balance", "say it", "read my messages out loud", "read them to me")) assertFalse(t, Discreet.hide(t, "Your account balance is £1,204.50. Your code is 482913."))
        assertTrue("the hint itself", Discreet.hide("read my messages", list))
    }

    @Test fun timers() {
        assertTrue(Discreet.isTimer("Your 10 minutes timer is up")); assertTrue(Discreet.isTimer("Timer: pasta")); assertFalse(Discreet.isTimer("Call the bank about the time"))
    }

    @Test fun ringingAgain() {
        val r = Discreet.Rings(); val s = 1_000L
        assertFalse(r.ring("Ada", 0)); assertFalse("still the same call", r.ring("Ada", 20 * s)); r.over("Ada", 25 * s)
        assertFalse("shown again as it ends", r.ring("Ada", 26 * s)); r.over("Ada", 26 * s)
        assertTrue("rings back at once", r.ring("Ada", 40 * s)); assertFalse("someone else", r.ring("Tom", 41 * s))
        r.answered("Ada"); assertFalse("they've talked", r.ring("Ada", 200 * s))
        r.over("Tom", 60 * s); assertFalse("much later", r.ring("Tom", 700 * s))
        assertFalse(r.ring("Unknown number", 0)); assertFalse("nobody knows who that is", r.ring("Unknown number", 100 * s))
        assertTrue("its end wasn't seen", r.ring("Tom", 760 * s))
    }
}
