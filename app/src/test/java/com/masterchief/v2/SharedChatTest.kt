package com.masterchief.v2

import com.masterchief.v2.conversation.SharedChat
import com.masterchief.v2.conversation.SharedChat.Kind
import com.masterchief.v2.conversation.SharedChat.Line
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What Cortana and Chief get to see of each other's chat. */
class SharedChatTest {
    private val now = 1_800_000_000_000L
    private fun at(min: Int, text: String, user: Boolean = true, kind: Kind = Kind.TALK) = Line(user, text, now - min * 60_000L, kind)

    @Test fun recentTalkIsPassedOnInOrder() {
        val b = SharedChat.block(listOf(at(12, "I'm meeting Ada at 3 on Friday"), at(11, "Noted.", user = false), at(0, "✓ Sent to Ada", user = false, kind = Kind.STATUS)), "Cortana", now)
        assertTrue(b, b.contains("(12 min ago) User: I'm meeting Ada at 3 on Friday\n- (11 min ago) Cortana: Noted.\n- (just now) Spartan OS: ✓ Sent to Ada"))
        assertTrue(b.contains("isn't a request to you"))
    }

    @Test fun nothingRecentAddsNothing() {
        assertEquals("", SharedChat.block(emptyList(), "Cortana", now))
        assertEquals("yesterday's", "", SharedChat.block(listOf(at(24 * 60, "Open WhatsApp")), "Cortana", now))
        assertEquals("no time known", "", SharedChat.block(listOf(Line(true, "Open WhatsApp", 0)), "Cortana", now))
    }

    @Test fun secretsStayWhereTheyWereSaid() {
        for (s in listOf("My password is hunter2", "The PIN is 4821", "your verification code is 1234", "my recovery phrase starts with apple"))
            assertEquals(s, "", SharedChat.block(listOf(at(1, s)), "Cortana", now))
        val b = SharedChat.block(listOf(at(1, "Pay 0123 456 789 tomorrow at 15:30")), "Cortana", now)
        assertTrue(b, b.contains("Pay [number] tomorrow at 15:30"))
    }

    @Test fun failuresAreNotPassedOffAsDone() =
        assertTrue(SharedChat.block(listOf(at(2, "No internet", user = false, kind = Kind.FAILED)), "Master Chief", now).contains("Failed: No internet"))

    @Test fun aScheduledJobIsNotTheUsersOrder() {
        val b = SharedChat.block(listOf(at(5, "Scheduled job “Noon Report” (due at 12:00). I approved these steps; carry them out now:\n1. Send Ada the report")), "Master Chief", now)
        assertTrue(b, b.contains("the scheduled job “Noon Report” started by itself"))
        assertFalse(b, b.contains("Send Ada") || b.contains("I approved"))
    }

    @Test fun itStaysSmall() {
        val b = SharedChat.block((60 downTo 1).map { at(it, "word ".repeat(400) + it) }, "Cortana", now)
        assertTrue("${b.length}", b.length < 3_000)
        assertTrue(SharedChat.block((60 downTo 1).map { at(it, "m$it") }, "Cortana", now).let { it.contains("User: m1") && it.contains("User: m10") && !it.contains("User: m11") })
    }
}
