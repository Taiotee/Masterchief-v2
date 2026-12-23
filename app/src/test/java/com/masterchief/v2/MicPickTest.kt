package com.masterchief.v2

import com.masterchief.v2.voice.MicPick
import com.masterchief.v2.voice.MicPick.Dev
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The phone's mic is used unless the user chose Bluetooth. Runs on every build. */
class MicPickTest {
    private val watch = Dev(1, "Watch")
    private val buds = Dev(2, "Buds")

    @Test fun phoneMeansPhone() = assertNull(MicPick.pick("phone", listOf(watch, buds), setOf("Buds")))

    @Test fun earbudsBeforeAWatch() {
        assertEquals(buds, MicPick.pick("bluetooth", listOf(watch, buds), setOf("Buds")))
        assertEquals(buds, MicPick.pick("auto", listOf(buds), emptySet()))
    }

    @Test fun nothingConnected() {
        assertNull(MicPick.pick("bluetooth", emptyList(), emptySet()))
        assertNull(MicPick.pick("auto", emptyList(), setOf("Speaker")))
    }

    @Test fun words() {
        assertEquals("bluetooth", MicPick.parse("Earbuds"))
        assertEquals("phone", MicPick.parse("built-in"))
        assertEquals("auto", MicPick.parse("automatic"))
        assertNull(MicPick.parse("loud"))
    }
}
