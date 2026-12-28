package com.masterchief.v2

import com.masterchief.v2.auto.PocketRules
import com.masterchief.v2.auto.PocketRules.How
import com.masterchief.v2.auto.PocketRules.Reading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Private things aren't said out loud in a pocket, and nothing else goes quiet by mistake. */
class PocketRulesTest {
    private fun at(near: Boolean?, lux: Float?, z: Float?, moving: Boolean = false, screen: Boolean = false) = PocketRules.inPocket(Reading(screen, near, lux, z, moving))

    @Test fun pocketOrBag() {
        assertTrue("walking", at(true, 0f, 1f, moving = true))
        assertTrue("sitting", at(true, 2f, -3f))
        assertTrue("in a bag, face down", at(true, 0f, -9.6f, moving = true))
        assertTrue("no light sensor", at(true, null, 1f))
        assertTrue("a phone whose cover sensor only works in calls", at(false, 0f, 2f))
        assertTrue(at(null, 0f, 2f))
    }

    @Test fun notAPocket() {
        assertFalse("in use, with a thumb on the sensor", at(true, 0f, 1f, screen = true))
        assertFalse("on the desk", at(false, 200f, 9.8f))
        assertFalse("on the bedside table at night", at(false, 0f, 9.8f))
        assertFalse("face down on the desk", at(true, 0f, -9.8f))
        assertFalse("something near it in daylight", at(true, 300f, 1f))
        assertFalse("no sensors", at(null, null, null))
    }

    @Test fun whatItDoes() {
        assertEquals(How.VIBRATE, PocketRules.how(on = true, pocket = true, earbuds = false, driving = false))
        assertEquals("in the ear", How.SPEAK, PocketRules.how(true, true, earbuds = true, driving = false))
        assertEquals("driving", How.SPEAK, PocketRules.how(true, true, false, driving = true))
        assertEquals("switched off", How.SPEAK, PocketRules.how(on = false, pocket = true, earbuds = false, driving = false))
        assertEquals(How.SPEAK, PocketRules.how(true, pocket = false, earbuds = false, driving = false))
        assertTrue(PocketRules.isEarbud("Galaxy Buds2") && PocketRules.isEarbud("OPPO Enco Air") && PocketRules.isEarbud("JBL Tune 230"))
        assertFalse(PocketRules.isEarbud("JBL Flip 5") || PocketRules.isEarbud("Living room speaker") || PocketRules.isEarbud("My Car"))
    }

    @Test fun aBedsideTableInTheDark() {
        val table = PocketRules.Reading(false, true, 0f, 9.7f, false)
        assertTrue(PocketRules.inPocket(table)); assertTrue(PocketRules.lyingStill(table))
        assertFalse(PocketRules.lyingStill(table.copy(moving = true)))
        assertFalse(PocketRules.lyingStill(table.copy(z = 2f)))
        assertFalse(PocketRules.lyingStill(table.copy(z = null)))
    }
}
