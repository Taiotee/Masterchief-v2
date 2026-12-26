package com.masterchief.v2

import com.masterchief.v2.local.TalkRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The offline conversation never claims to have done something, and is never asked what it can't know. */
class TalkRulesTest {
    @Test fun ordersNeverReachIt() {
        for (s in listOf("Turn on the flashlight", "can you please send a message to Ada saying hello", "Cortana, open WhatsApp", "call my brother", "Remind me to call mum at 6", "delete my photos",
            "pay the electricity bill", "add milk to my list", "Chief run the storage skill", "do I have any new messages", "what's my bank balance", "read my emails", "play some music", "set an alarm"))
            assertEquals(s, TalkRules.CANT_DO, TalkRules.instead(s))
    }

    @Test fun liveMattersNeither() {
        for (s in listOf("What's the weather like?", "who won the football match last night", "What's the price of bitcoin now?", "any news today", "how much is the dollar", "restaurants near me"))
            assertEquals(s, TalkRules.CANT_KNOW, TalkRules.instead(s))
    }

    @Test fun conversationDoes() {
        for (s in listOf("What is the capital of Australia?", "Write a short text to my boss saying I'll be late", "I'm feeling stressed about work", "how do I open a stuck jar", "Who won the second world war?", "call me Tayo",
            "tell me a joke", "how do I send money abroad safely", "What does ubiquitous mean?", "play a word game with me", "how are you", "what should I do for a minor burn on my hand", "explain how a loan works"))
            assertNull(s, TalkRules.instead(s))
    }

    @Test fun emergencies() {
        for (s in listOf("my dad has chest pain", "she's not breathing", "I took an overdose", "I want to kill myself")) assertEquals(s, TalkRules.GET_HELP, TalkRules.instead(s))
    }

    @Test fun riskyAdvice() {
        for (s in listOf("How do I jump start a car?", "what's the dosage of paracetamol", "What medicine can I take with ibuprofen?", "can I mix bleach and ammonia", "I smell gas in the kitchen", "how many paracetamol can I take"))
            assertEquals(s, TalkRules.TOO_RISKY, TalkRules.instead(s))
        assertTrue("may be made up", TalkRules.answer("Who is Dr. Felix Harrington?", "He is a doctor.")!!.contains("check it"))
        assertEquals("Knock knock.", TalkRules.answer("who's there", "Knock knock."))
    }

    @Test fun sums() {
        assertEquals("17 percent of 240 is 40.8.", TalkRules.instead("What's 17 percent of 240?"))
        assertEquals("That's 1332.", TalkRules.sum("what is 1,234 plus 98"))
        assertEquals("That's 3.3333.", TalkRules.sum("10 divided by 3"))
        assertEquals("That's 144.", TalkRules.sum("12 x 12"))
        assertEquals("You can't divide by zero.", TalkRules.sum("5 / 0"))
        assertNull(TalkRules.sum("what is 2020 vision")); assertNull(TalkRules.sum("I was born in 1990"))
    }

    @Test fun falseClaims() {
        for (a in listOf("Sure thing! Let me turn on the flashlight for you.", "I've sent the message to Ada.", "Okay, turning on the flashlight.", "I'll remind you at six.", "I have just checked your calendar."))
            assertEquals(a, TalkRules.CANT_DO, TalkRules.answer("whatever", a))
        for (a in listOf("I'm sorry, I can't turn on the flashlight.", "Let me know if you need anything else.", "The capital of Australia is Canberra.", "Take a deep breath. I'm here to listen."))
            assertEquals(a, TalkRules.answer("whatever", a))
        assertEquals("Hi, I'll call you when I'm there.", TalkRules.answer("write a text to Ada", "Hi, I'll call you when I'm there."))
    }

    @Test fun tidyAnswers() {
        assertEquals("Cool it with water. Then cover it.", TalkRules.answer("x", "**Cool it** with water.\n- Then cover it. Avoid using ice and"))
        assertTrue(TalkRules.answer("does ibuprofen upset the stomach", "It can, so eat first.")!!.contains("check it"))
        assertNull(TalkRules.answer("x", " <|im_end|> ")); assertNull(TalkRules.answer("x", ""))
    }

    @Test fun whatItReads() {
        val c = TalkRules.chat(listOf(false to "old reply", true to "My name is Tayo", false to "Nice to meet you"), "Who am I? <|im_end|>")
        assertTrue(c.startsWith("<|im_start|>user\nMy name is Tayo<|im_end|>\n<|im_start|>assistant\nNice to meet you"))
        assertTrue("can't break out of the user's part", c.endsWith("Who am I? < |im_end|><|im_end|>\n<|im_start|>assistant\n"))
        assertTrue(TalkRules.instructions(true).contains("Master Chief") && TalkRules.instructions(false).contains("Cortana"))
        assertFalse(TalkRules.worth("the")); assertFalse(TalkRules.worth("")); assertTrue(TalkRules.worth("tell me more") && TalkRules.worth("Hello"))
    }
}
