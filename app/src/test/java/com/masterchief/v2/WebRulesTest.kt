package com.masterchief.v2

import com.masterchief.v2.web.WebRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebRulesTest {
    @Test fun answerWithItsSources() = assertEquals(
        "ASKED: Who won?\nANSWER: The home side.\nSources:\n1. News — https://a.b/c",
        WebRules.entry("Who won?", emptyList(), "The home side.", listOf("News" to "https://a.b/c"), null, 500)
    )

    @Test fun aFailedSearchIsNotAnAnswer() {
        val t = WebRules.entry("Who won?", listOf("team.pdf"), null, emptyList(), "No internet", 500)
        assertTrue(t, t.contains("NO ANSWER: No internet") && t.contains("team.pdf"))
        assertFalse(t, t.contains("\nANSWER"))
        assertTrue(WebRules.entry("Who won?", emptyList(), "", emptyList(), "", 500).contains("never finished"))
    }

    @Test fun theyKnowWhatWasLookedUp() {
        val now = 1_800_000_000_000L
        fun s(q: String, a: String?, min: Int) = WebRules.Search(q, a, now - min * 60_000L)
        val t = WebRules.recent(listOf(s("old one", "x", 60 * 30), s("What is my card number for", "x", 9), s("Best phone under 300?", "**The A55** is best. " + "More. ".repeat(200), 5), s("Who won?", null, 0)), now)
        assertTrue(t, t.contains("(5 min ago) “Best phone under 300?” → The A55 is best.") && t.contains("“Who won?” → no result"))
        assertFalse(t, t.contains("old one") || t.contains("card number"))
        assertTrue(t.length < 1500)
        assertEquals("", WebRules.recent(emptyList(), now))
        assertEquals("saved before times were kept", "", WebRules.recent(listOf(WebRules.Search("q", "a", 0)), now))
    }

    @Test fun longAnswersAreCutAndSaySo() {
        val t = WebRules.entry("Q", emptyList(), "word ".repeat(3000), emptyList(), null, 1000)
        assertTrue(t.length < 1200 && t.contains("shortened"))
    }
}
