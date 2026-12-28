package com.masterchief.v2

import com.masterchief.v2.auto.CardRules
import com.masterchief.v2.docs.Duplicates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Clean-up on a memory card: protection holds there too, and a backup on the card is never a "duplicate". Runs on every build. */
class CardRulesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val phone = "/storage/emulated/0"
    private val card = "/storage/1A2B-3C4D"

    @Test fun samePathOnPhoneAndCard() {
        assertEquals("DCIM/Camera/a.jpg", CardRules.rel("$phone/DCIM/Camera/a.jpg", phone))
        assertEquals("DCIM/Camera/a.jpg", CardRules.rel("$card/DCIM/Camera/a.jpg", phone))
        assertEquals("", CardRules.rel(card, phone))
        assertEquals("Memory card/Download/x.apk", CardRules.show("$card/Download/x.apk", phone))
        assertEquals("Download/x.apk", CardRules.show("$phone/Download/x.apk", phone))
    }

    @Test fun protectionHoldsOnTheCard() {
        val prot = listOf("DCIM/Family")
        for (root in listOf(phone, card)) {
            assertTrue(CardRules.isProtected(CardRules.rel("$root/Documents/will.pdf", phone), emptyList()))
            assertTrue(CardRules.isProtected(CardRules.rel("$root/DCIM/family/a.jpg", phone), prot))
            assertTrue(CardRules.isProtected(CardRules.rel("$root/.SpartanBin/a.jpg", phone), emptyList()))
            assertFalse(CardRules.isProtected(CardRules.rel("$root/DCIM/Family2/a.jpg", phone), prot))
        }
    }

    @Test fun aCardThatIsOutHasNoRoot() {
        assertNull(CardRules.rootOf("$card/.SpartanBin/a.jpg", listOf(phone)))
        assertEquals(card, CardRules.rootOf("$card/.SpartanBin/a.jpg", listOf(phone, card)))
        assertNull(CardRules.rootOf("/storage/1A2B-3C4DE/a.jpg", listOf(phone, card)))
    }

    @Test fun aBackupOnTheCardIsNotADuplicate() {
        val a = tmp.newFolder("phone"); val b = tmp.newFolder("card")
        val photo = ByteArray(200_000) { (it * 31).toByte() }
        fun put(dir: File, name: String) = File(dir, name).apply { writeBytes(photo) }
        val p = put(a, "photo.jpg"); val c = put(b, "photo.jpg")
        assertTrue(Duplicates.groups(listOf(listOf(p), listOf(c))).isEmpty())
        val extra = put(b, "photo (1).jpg")
        val g = Duplicates.groups(listOf(listOf(p), listOf(c, extra))).single()
        assertEquals(c, g.keep); assertEquals(listOf(extra), g.extra)
    }
}
