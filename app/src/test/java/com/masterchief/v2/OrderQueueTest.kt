package com.masterchief.v2

import com.masterchief.v2.conversation.OrderQueue
import com.masterchief.v2.voice.Orders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Orders must never pile up and run later by surprise, and one Stop must be understood. Runs on every build. */
class OrderQueueTest {
    @Test fun freshOrdersRunOldOnesDont() {
        assertTrue(OrderQueue.stillWanted(2_000, trouble = false))
        assertTrue("given just before the connection failed", OrderQueue.stillWanted(20_000, trouble = true))
        assertTrue("the job in front was simply working", OrderQueue.stillWanted(100_000, trouble = false))
        assertFalse(OrderQueue.stillWanted(46_000, trouble = true))
        assertFalse(OrderQueue.stillWanted(181_000, trouble = false))
    }

    @Test fun repeatsAreIgnored() {
        assertTrue(OrderQueue.repeats("Open Chrome", "Cortana, please open Chrome now"))
        assertTrue(OrderQueue.repeats("can you message Ada that I'm late", "Message Ada that I'm late."))
        assertFalse(OrderQueue.repeats("Open Chrome", "Open WhatsApp"))
        assertFalse(OrderQueue.repeats("Message Ada", "Message Ade"))
        assertFalse("said twice means twice", OrderQueue.repeats("Scroll down", "Scroll down"))
        assertFalse(OrderQueue.repeats("next song", "next song"))
        assertFalse(OrderQueue.repeats("please", "please"))
    }

    @Test fun answersToDoYouStillWantThem() {
        listOf("Yes", "yes please", "Yeah, do them", "Okay Cortana, go ahead", "do it", "Yes, do both of them").forEach { assertEquals(it, true, OrderQueue.answer(it)) }
        listOf("No", "No thanks", "Forget them", "never mind", "don't", "No, leave it", "Cancel everything").forEach { assertEquals(it, false, OrderQueue.answer(it)) }
        listOf("Yes but only the first one", "What were they?", "Open YouTube", "No, open YouTube instead", "okay").forEach { assertNull(it, OrderQueue.answer(it)) }
    }

    @Test fun whatTheUserIsTold() {
        val r = OrderQueue.report(listOf("open Chrome.", "message Ada"), offline = false)
        assertTrue(r, r.contains("these 2 things: “open Chrome”; “message Ada”") && r.endsWith("Do you still want them?"))
        assertFalse("no question while there's no connection", OrderQueue.report(listOf("open Chrome"), offline = true).contains("?"))
        assertEquals("open Chrome", OrderQueue.redo(listOf("open Chrome")))
        assertEquals("Do these now, in this order: 1. open Chrome; 2. message Ada.", OrderQueue.redo(listOf("open Chrome", "message Ada.")))
    }

    @Test fun oneStopInManyWords() {
        listOf("Stop", "Stop everything", "Cortana, stop all the tasks now", "cancel all of them", "Stop that task", "abort the mission", "stop all", "Chief, stop doing that")
            .forEach { assertTrue(it, Orders.isStop(it)) }
        listOf("Stop the music", "Cancel my 3pm reminder", "Stop WhatsApp notifications", "cancel the dentist appointment", "Forget what I said about Ada")
            .forEach { assertFalse(it, Orders.isStop(it)) }
    }
}
