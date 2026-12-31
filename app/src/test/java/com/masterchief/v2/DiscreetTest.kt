package com.masterchief.v2

import com.masterchief.v2.voice.Discreet
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every answer is spoken, unless the user asks to only be shown it. */
class DiscreetTest {
    @Test fun justShowMe() {
        for (t in listOf("What's my balance? Just show me", "just show me my messages", "read my emails but don't read them out", "what's the code, don’t say it out loud",
            "what did Ada say, put it in the chat", "only show me", "tell me without saying it aloud")) assertTrue(t, Discreet.justShow(t))
    }

    @Test fun everythingElseIsSpoken() {
        for (t in listOf("what's my balance", "read my messages", "what does WhatsApp Business cost", "what did the prime minister say today", "clean up my notifications",
            "what do you mean by that message", "show me the weather", "what's the code", "text Ada but don't say that I'm late", "read it out", "why did you put it there")) assertFalse(t, Discreet.justShow(t))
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
