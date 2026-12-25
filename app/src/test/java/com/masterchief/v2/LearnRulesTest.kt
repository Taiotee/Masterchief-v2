package com.masterchief.v2

import com.masterchief.v2.local.LearnRules
import com.masterchief.v2.local.LearnRules.Call
import com.masterchief.v2.local.LearnRules.Lesson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LearnRulesTest {
    private val opay = Call("open_app", mapOf("name" to "OPay"), "Opened OPay.\n\nSCREEN — app: OPay")

    @Test fun `remembers the user's own words for a simple action`() {
        assertEquals(Lesson("open my bank", "open_app", mapOf("name" to "OPay")), LearnRules.lesson("Chief, open my bank please.", listOf(opay)))
        assertEquals(Lesson("open my bank", "open_app", mapOf("name" to "OPay")), LearnRules.lesson("open my bank", listOf(opay, Call("look_at_screen", emptyMap(), "…"))))
        assertEquals("run_routine", LearnRules.lesson("I'm going to bed", listOf(Call("run_routine", mapOf("name" to "night"), "Night mode on.")))?.tool)
    }

    @Test fun `never learns anything that isn't on the short list`() {
        for (t in listOf("send_text", "send_in_app", "delete_files", "clear_notifications", "power_off", "install_update", "tap", "type_text", "cancel_reminder", "propose_app_change", "send_email", "set_reminder"))
            assertNull(t, LearnRules.lesson("open my bank", listOf(Call(t, mapOf("name" to "x"), "Done."))))
        assertEquals(setOf("open_app", "run_routine", "set_brightness", "do_not_disturb"), LearnRules.ALLOWED.keys)
        assertFalse(LearnRules.allowed("open_app", mapOf("name" to "OPay", "text" to "x")))
    }

    @Test fun `skips what failed, did more, or depends on the moment`() {
        assertNull(LearnRules.lesson("open my bank", listOf(Call("open_app", mapOf("name" to "Bank"), "No installed app called \"Bank\"."))))
        assertNull(LearnRules.lesson("open my bank", listOf(opay, Call("tap", mapOf("text" to "Transfer"), "Tapped."))))
        for (s in listOf("open it", "open that one again", "open Ada's chat", "open my bank and check the balance", "don't open my bank", "open the site for my bank", "send money to Ada", "bank"))
            assertNull(s, LearnRules.lesson(s, listOf(opay)))
    }

    @Test fun `needs to work twice before skipping the AI, and starts again after a mistake`() {
        assertTrue(LearnRules.usable(1, noAi = true)); assertFalse(LearnRules.usable(1, noAi = false)); assertTrue(LearnRules.usable(2, noAi = false))
        assertEquals(1, LearnRules.next(5, same = false))
        assertFalse(LearnRules.usable(LearnRules.AFTER_WRONG, noAi = true))
        assertFalse(LearnRules.usable(LearnRules.next(LearnRules.AFTER_WRONG, true), noAi = true))
    }
}
