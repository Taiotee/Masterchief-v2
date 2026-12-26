package com.masterchief.v2

import com.masterchief.v2.local.Pages
import com.masterchief.v2.local.Reflex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/** Spartan can take the user to its own pages, without mistaking apps or requests for them. */
class PagesTest {
    private val apps = listOf("Settings", "Gmail", "WhatsApp", "Voice Recorder", "Chrome")
    private fun hit(s: String) = Reflex.parse(s, LocalDateTime.of(2026, 12, 26, 9, 0)) { apps }
    private fun page(s: String) = (hit(s) as? Reflex.Do)?.takeIf { it.tool == "open_page" }?.args?.get("page")

    @Test fun `asking for a page opens it`() {
        for (s in listOf("Open systems and go to skills", "Cortana, open systems then go to skills", "Go to skills", "Open the skills page", "Take me to my skills",
            "Open skills in systems", "Show me your skills list", "Can you open the system and go to skills please")) assertEquals(s, "SKILLS", page(s))
        for (s in listOf("Open systems", "Go to the systems page", "Open Spartan settings", "Take me to your settings")) assertEquals(s, "SYSTEMS", page(s))
        assertEquals("VOICE", page("Open systems and go to voice settings"))
        assertEquals("MEMORY", page("Go to memory in systems"))
    }

    @Test fun `apps and other requests are left alone`() {
        for (s in listOf("Open settings", "Open Gmail", "Open Voice Recorder", "Open WhatsApp and go to skills group", "Approve the skill", "Open systems and approve my skill",
            "Teach yourself a new skill", "Run my storage skill", "Show me skills for a job interview", "Open systems and go to the moon", "Don't open skills")) assertEquals(s, null, page(s))
        assertFalse((hit("Open settings") as Reflex.Do).tool == "open_page")
    }

    @Test fun `it can move around and work everyday switches`() {
        for (t in listOf("COMMAND", "CORTANA", "CHIEF", "WEB", "SYSTEMS")) assertTrue(Pages.mayPress(t, "", "Systems"))
        assertTrue(Pages.mayPress("SYSTEMS", Pages.MAIN, "Voice & sound Voices, wake word, listening, sound effects, boot music"))
        assertTrue(Pages.mayPress("SYSTEMS", "VOICE", "Speak replies"))
        assertTrue(Pages.mayPress("SYSTEMS", "LOOK", "Animated boot sequence"))
    }

    @Test fun `approvals and protections are never pressed for the user`() {
        for (t in listOf("COMMAND", "CORTANA", "CHIEF", "WEB", "")) for (l in listOf("Approve", "Yes", "Send", "Do it", "")) assertFalse("$t $l", Pages.mayPress(t, Pages.MAIN, l))
        for (g in listOf("UPDATES", "SECURITY", "ACCESS", "AI", "AUTO", "FINANCE", "EXTRAS", Pages.PICKER, "")) for (l in listOf("Approve", "On", "Run", "Off"))
            assertFalse("$g $l", Pages.mayPress("SYSTEMS", g, l))
        for (g in listOf(Pages.MAIN, "VOICE", "LOOK")) for (l in listOf("APPROVE", "Erase memories", "Answer only my voice", "Clear key", "Allow", "Delete voice file", "Unlock"))
            assertFalse("$g $l", Pages.mayPress("SYSTEMS", g, l))
    }
}
