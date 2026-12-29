package com.masterchief.v2

import com.masterchief.v2.conversation.Corrections
import com.masterchief.v2.voice.Orders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A misheard request that is put right must not be carried out as well, and separate requests must never be dropped. */
class CorrectionsTest {
    @Test fun announced() {
        listOf("No, I said message Ade", "I meant Sarah", "Sorry, I meant the other one", "I didn't say that", "That's not what I said, open Chrome", "You misheard me", "Scratch that, open YouTube", "I said open Chrome", "Wrong person")
            .forEach { assertTrue(it, Corrections.marked(it)) }
        listOf("No", "No thanks", "Open Chrome", "I meant to ask you about the weather", "I said that yesterday", "I said to my brother I'd call", "What did I say?", "Tell Ada I said hello", "That's right", "You are right", "Don't send it", "Ignore Temu notifications")
            .forEach { assertFalse(it, Corrections.marked(it)) }
    }

    @Test fun nothingNew() {
        listOf("That's not what I said", "No, that's wrong", "I didn't say that", "You misheard me", "Scratch that").forEach { assertTrue(it, Corrections.nothingNew(it)) }
        listOf("That's not what I said, I said open Chrome", "No I said Ade", "Stop", "Wrong person, message Ade").forEach { assertFalse(it, Corrections.nothingNew(it)) }
    }

    @Test fun saidAgainWithoutAnnouncingIt() {
        assertTrue(Corrections.saidAgain("Message Ade that I'm running late", "Message Ada that I'm running late"))
        assertTrue(Corrections.saidAgain("open the Barclays banking app", "open the Berkeley's banking app"))
        listOf(
            "Set an alarm for 6 30" to "Set an alarm for 7 30", "Remind me on Monday to pay the rent" to "Remind me on Friday to pay the rent",
            "Turn on the wifi please" to "Turn off the wifi please", "Also message Ade that I'm late" to "Message Ada that I'm late",
            "Open Chrome" to "Open WhatsApp", "Scroll down" to "Scroll down", "Message Ada hello" to "Play some music", "Open Maps" to "Open Mail",
        ).forEach { (n, o) -> assertFalse("$n / $o", Corrections.saidAgain(n, o)) }
    }

    @Test fun whatIsReplaced() {
        assertEquals(setOf(0), Corrections.replaced("No, I meant Ade", listOf("Message Ada I'm late"), true))
        assertEquals("the music stays", setOf(0), Corrections.replaced("No, I said message Ade that I'm late", listOf("Message Ada that I'm late", "Play some music"), true))
        assertEquals("every wrong try", setOf(0, 1), Corrections.replaced("message Ade that I'm late", listOf("Message Ada that I'm late", "Message Eddie that I'm late"), true))
        assertEquals(setOf(1, 2), Corrections.replaced("no, Ade", listOf("play music", "message Ada I'm late", "message Edda I'm late"), true))
        assertEquals("something else was said in between", emptySet<Int>(), Corrections.replaced("no, I meant Niger", listOf("clean up my storage"), false))
        assertEquals(emptySet<Int>(), Corrections.replaced("x", emptyList(), true))
    }

    @Test fun theAisVerdict() {
        assertEquals(setOf(0, 2), Corrections.verdict("1, 3", 3))
        assertEquals(setOf(1), Corrections.verdict("2.", 2))
        listOf("NONE", "none", "", "I think 1", "7", "0", "Request 1 was wrong").forEach { assertEquals(it, emptySet<Int>(), Corrections.verdict(it, 3)) }
    }

    @Test fun aRightNameIsNotALateTranscript() {
        assertTrue(Orders.late("message Ada", "message Ada that I'm late", true))
        assertFalse(Orders.late("message Ade that I'm running late", "message Ada that I'm running late", true))
        assertFalse(Orders.late("No, I said message Ada", "message Ada no I said", false))
        assertTrue("Gemini's wording differs a little", Orders.late("message Ada that I'm running late", "Message Ada that they are running late I'm", false))
    }
}
