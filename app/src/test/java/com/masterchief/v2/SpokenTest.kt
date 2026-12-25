package com.masterchief.v2

import com.masterchief.v2.local.Reflex
import com.masterchief.v2.local.Spoken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class SpokenTest {
    private val now = LocalDateTime.of(2026, 12, 25, 14, 30)
    private val apps = listOf("WhatsApp", "Chrome", "YouTube", "OPay", "TikTok", "Google Maps", "My Files", "Play Store", "Notes", "Notes", "1Password", "Spartan OS")
    private val all = Spoken.phrases(apps, listOf("open my bank"))

    @Test fun `every expected sentence is a command Spartan can do`() {
        all.forEach { (said, means) ->
            if (said != "open my bank") Reflex.parse(means, now) { apps }.let { assertTrue("$said → $means → $it", it is Reflex.Do || it is Reflex.Ask) }
        }
    }

    @Test fun `app names are spelt as they sound`() {
        assertEquals("open WhatsApp", Spoken.command("open what's app", all))
        assertEquals("open OPay", Spoken.command("open oh pay", all))
        assertEquals("open TikTok", Spoken.command("launch tick tock", all))
        assertEquals("open YouTube", Spoken.command("please open you tube", all))
        assertTrue(Spoken.names("1Password").isEmpty())
        assertEquals("wake me up at six thirty am", Spoken.command("wake me up at six thirty a m", all))
    }

    @Test fun `anything unclear is not a command`() {
        for (s in listOf("[unk] open chrome", "open chrome [unk]", "don't open chrome", "open chrome and", "", "[unk]")) assertNull(s, Spoken.command(s, all))
        assertFalse(all.keys.any { "don't" in it || " and " in it || "send" in it || "delete" in it || "pay the" in it })
    }

    @Test fun `answers and small slips`() {
        for (s in Spoken.ANSWERS - "[unk]") assertTrue(s, Reflex.yesNo(s) != null)
        assertEquals("remind me to drink water in ten minutes", Spoken.mend("remind me to drink water and ten minutes"))
        assertEquals("remind me to buy bread and milk tomorrow at nine", Spoken.mend("remind me to buy bread and milk tomorrow at nine"))
        assertEquals("open chrome and ten minutes", Spoken.mend("open chrome and ten minutes"))
    }
}
