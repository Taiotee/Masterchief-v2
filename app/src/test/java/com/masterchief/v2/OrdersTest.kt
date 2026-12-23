package com.masterchief.v2

import com.masterchief.v2.voice.Orders
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Spoken orders must reach the operator's model even when the live voice refuses, forgets or pretends. Runs on every build. */
class OrdersTest {

    @Test fun ordersAreRecognised() = listOf(
        "Open Chrome and go to bbc.com", "Chief, open WhatsApp", "Can you please turn on Bluetooth", "Okay Cortana, send Ada a message",
        "Remind me to call the bank tomorrow at 3 pm", "Tell Ada I'm running late", "I want you to scroll down", "Do it now",
        "Go ahead.", "Try again", "Check my balance", "Set an alarm for six", "Call mum", "Master Chief, launch my banking app",
        "No, open the other one", "Read my messages", "Clear my notifications",
        "Approve wind down", "Yes, I approve it", "Approved",
    ).forEach { assertTrue("Should be an order: $it", Orders.isOrder(it)) }

    @Test fun talkIsNotAnOrder() = listOf(
        "How are you today?", "Tell me a joke", "What do you think about football?", "Call me boss", "I opened a shop last year",
        "Thanks, that was great", "Why is the sky blue?", "Show me how gravity works",
    ).forEach { assertFalse("Should not be an order: $it", Orders.isOrder(it)) }

    @Test fun refusedOrPretendedOrdersArePassedOn() {
        assertTrue(Orders.missed("Open my bank app", "I'm sorry, I can't do that.", false))
        assertTrue(Orders.missed("Open Chrome", "Done, Chrome is open.", false))
        assertTrue(Orders.missed("Chrome, BBC", "I've opened it for you.", false))
        assertTrue(Orders.missed("Do I have any new messages?", "No, nothing new.", false))
        assertTrue("an answer to the operator's question", Orders.missed("Yes", "Great.", true))
    }

    @Test fun talkAndClarifyingAreLeftAlone() {
        assertFalse(Orders.missed("Send a message to Ada", "What should it say?", false))
        assertFalse(Orders.missed("How are you?", "Never better, Spartan.", false))
        assertFalse(Orders.missed("Tell me about Mars", "Mars is the fourth planet.", false))
        assertFalse(Orders.missed("Stop", "Okay.", true))
        assertFalse(Orders.missed("", "I've opened it.", false))
    }

    @Test fun stoppingAJob() {
        listOf("Stop", "Cancel that", "Chief, stop it now", "Never mind", "Abort the mission").forEach { assertTrue(it, Orders.isStop(it)) }
        listOf("Cancel my 3 pm reminder", "Stop the music", "Don't stop").forEach { assertFalse(it, Orders.isStop(it)) }
    }

    @Test fun lateTranscriptIsNotASecondOrder() {
        assertTrue(Orders.same("open chrome and go to bbc", "Open Chrome and go to bbc.com"))
        assertFalse(Orders.same("send Ada a message", "Open Chrome and go to bbc.com"))
        assertFalse("more detail is a new order", Orders.same("message Ada that I'm running late", "message Ada"))
    }

    @Test fun emptyTalkIsKeptFromTheOperator() {
        assertTrue(Orders.isEmptyTalk("I can’t operate banking apps."))
        assertFalse(Orders.isEmptyTalk("Mars is the fourth planet."))
    }
}
