package com.masterchief.v2

import com.masterchief.v2.messages.MessageRules
import com.masterchief.v2.messages.MessageRules.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Nothing may be sent in the user's name without their own clear yes to what was read out. Runs on every build. */
class MessageRulesTest {
    private fun say(t: String, last: Boolean = true, sensitive: Boolean = false, who: String = "Ada Obi on WhatsApp") = MessageRules.decide(t, who, last, sensitive)

    @Test fun aClearYesSends() = listOf(
        "Yes", "yes please", "Yeah, send it", "Send it", "Okay Cortana, send it now", "Approve", "I approve", "Approved, send it", "Go ahead and send it",
        "Yes, send the message", "Send it to Ada", "Send that to Ada please", "Yes, that's fine", "That's right", "Confirm", "go ahead", "send it to her",
    ).forEach { assertEquals(it, Decision.SEND, say(it)) }

    @Test fun anythingElseDoesNot() = listOf(
        "Okay", "Sure", "Hmm", "Send it?", "Don't send it", "Yes but say 6 o'clock", "Send it to Bola", "Send it tomorrow", "Yes, make it shorter", "No, say I'm busy",
        "Send it to Ada and Bola", "Tell her I said hi", "Is it sent", "Change it to Friday", "He said send it", "What time is it", "send Bola a message", "Don't approve it", "not yet", "yes I am coming home",
    ).forEach { assertNotEquals(it, Decision.SEND, say(it)) }

    @Test fun changesGoToTheAi() = listOf(
        "Yes but say 6 o'clock", "Make it shorter", "No, say I'm busy", "Send it to Bola", "Send it tomorrow", "Add that I'll call later",
    ).forEach { assertEquals(it, Decision.NONE, say(it)) }

    @Test fun noMeansNo() = listOf("No", "Don't send it", "Cancel", "Cancel the message", "Never mind", "No, leave it", "No thanks", "Stop", "Okay, don't send it", "Forget it", "not now")
        .forEach { assertEquals(it, Decision.CANCEL, say(it)) }

    @Test fun readItAgain() = listOf("Read it again", "Can you repeat that", "What does it say", "say that again please", "Read it to me").forEach { assertEquals(it, Decision.READ, say(it)) }

    @Test fun unclearAsksAgain() = listOf("Okay", "Sure", "Send it?", "alright").forEach { assertEquals(it, Decision.UNCLEAR, say(it)) }

    @Test fun moneyAndCodesNeedTheWord() {
        assertEquals(Decision.UNCLEAR, say("Yes", sensitive = true))
        assertEquals(Decision.SEND, say("Yes, send it", sensitive = true))
        assertEquals(Decision.SEND, say("Approve", sensitive = true))
        listOf("My account number is 0123456789", "The OTP is 4821", "I'll transfer it", "Send ₦5,000").forEach { assertNotNull(it, MessageRules.sensitive(it)) }
        listOf("I'll be there by 5", "Happy birthday Ada!").forEach { assertNull(it, MessageRules.sensitive(it)) }
    }

    @Test fun itMustHaveJustBeenReadOut() {
        listOf("Yes", "Go ahead", "Approve", "No", "Okay", "read it again", "Delete the message").forEach { assertEquals(it, Decision.NONE, say(it, last = false)) }
        assertEquals("read it first", Decision.READ, say("Send it", last = false))
        assertEquals(Decision.CANCEL, say("Don't send it", last = false))
    }

    @Test fun spartansOwnVoiceNeverApproves() {
        val r = MessageRules.readOut("Text", "Ada Obi", "Hi Ada, see you at 5", "it's about money", 1)
        assertTrue(r, r.contains("“Hi Ada, see you at 5”") && r.endsWith("Shall it go?"))
        (r.split(Regex("[.,?“”:]")) + r + MessageRules.askAgain(true) + MessageRules.askAgain(false).split(Regex("[.,?]")) + MessageRules.askAgain(true).split(Regex("[.,?]")))
            .forEach { assertNotEquals("“$it”", Decision.SEND, say(it)) }
    }

    @Test fun theMessageIsSaidOnce() {
        assertEquals("", MessageRules.besides("Draft ready: Hi Ada, see you at 5", listOf("Hi Ada, see you at 5")))
        assertEquals("", MessageRules.besides("I've drafted it, waiting for your approval.", listOf("Hi")))
        assertEquals("It's 24 degrees and sunny in Lagos.", MessageRules.besides("It's 24 degrees and sunny in Lagos.", listOf("Hi Ada, see you at 5")))
        assertFalse(MessageRules.readOut("Text", "Ada", "Hi", null, 0).contains("Careful"))
    }

    @Test fun onlyTheExactWordsCount() {
        assertTrue(MessageRules.same("Hi  Ada,\nsee you", "Hi Ada, see you"))
        listOf("" to "👍", "I sent ₦500" to "I sent $500", "Can you come?" to "Can you come", "at 5.30" to "at 5 30").forEach { (a, b) -> assertFalse("$a / $b", MessageRules.same(a, b)) }
    }
}
