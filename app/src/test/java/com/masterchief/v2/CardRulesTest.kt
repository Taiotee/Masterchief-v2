package com.masterchief.v2

import com.masterchief.v2.storage.CardRules
import com.masterchief.v2.storage.CardRules.Kind
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Only the user's own files may move to the memory card, and only as far as it has proved itself. */
class CardRulesTest {
    @Test fun whatMayMove() {
        assertEquals(Kind.PHOTOS, CardRules.kind("DCIM/Camera/a.jpg")); assertEquals(Kind.VIDEOS, CardRules.kind("DCIM/Camera/a.MP4")); assertEquals(Kind.VIDEOS, CardRules.kind("Movies/x/a.mkv"))
        assertEquals(Kind.SCREENSHOTS, CardRules.kind("Pictures/Screenshots/a.png")); assertEquals(Kind.SCREENSHOTS, CardRules.kind("DCIM/Screenshots/a.jpg"))
        assertEquals(Kind.DOWNLOADS, CardRules.kind("Download/a.pdf")); assertEquals(Kind.DOCUMENTS, CardRules.kind("Documents/a.pdf")); assertEquals(Kind.MUSIC, CardRules.kind("Music/a.mp3"))
    }

    @Test fun whatStays() {
        for (r in listOf("Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/a.jpg", "WhatsApp/Media/a.jpg", "Documents/SpartanOS/Recordings/a.m4a", ".SpartanBin/a.jpg",
            "DCIM/.thumbnails/a.jpg", "Download/.part", "Spartan backup/DCIM/a.jpg", "SomeApp/data.db", "a.jpg", "DCIM/Camera/a.xyz")) assertEquals(r, null, CardRules.kind(r))
    }

    @Test fun whatTheyAskFor() {
        assertEquals(setOf(Kind.VIDEOS), CardRules.kinds("my old videos")); assertEquals(setOf(Kind.PHOTOS, Kind.VIDEOS), CardRules.kinds("photos, videos")); assertEquals(setOf(Kind.PHOTOS), CardRules.kinds("pictures"))
        assertEquals(setOf(Kind.DOWNLOADS, Kind.DOCUMENTS), CardRules.kinds("downloads and documents")); assertEquals(emptySet<Kind>(), CardRules.kinds("things")); assertEquals(setOf(Kind.MUSIC), CardRules.kinds("music"))
    }

    @Test fun onlyWhatFits() {
        assertEquals(2, CardRules.fit(listOf(4, 4, 4), 10, 1)); assertEquals(3, CardRules.fit(listOf(4, 4, 4), 13, 1)); assertEquals(0, CardRules.fit(listOf(4), 3, 1))
        assertTrue(CardRules.proven(990, 1000)); assertFalse("only a part", CardRules.proven(100, 1000)); assertFalse("never tested", CardRules.proven(0, 1000)); assertTrue(CardRules.proven(Long.MAX_VALUE, 1000))
    }

    @Test fun everyBlockIsDifferent() {
        val a = ByteArray(4096); val b = ByteArray(4096)
        CardRules.fill(7, 1234, a); CardRules.fill(7, 1234, b); assertArrayEquals("can be made again to compare", a, b)
        val seen = HashSet<Int>()
        for (n in 0L until 2000L) { CardRules.fill(n, 1234, b); assertTrue(seen.add(b.contentHashCode())) }
        CardRules.fill(7, 99, b); assertFalse("left over from an earlier test", a.contentEquals(b))
    }

    @Test fun names() {
        assertEquals("a.jpg", CardRules.other("a.jpg") { false }); assertEquals("a (3).jpg", CardRules.other("a.jpg") { it in setOf("a.jpg", "a (2).jpg") }); assertEquals("a (2)", CardRules.other("a") { it == "a" })
        assertEquals("about 20 minutes", CardRules.about(20 * 60_000L)); assertEquals("about 3 hours", CardRules.about(3 * 3_600_000L)); assertEquals("under a minute", CardRules.about(5_000))
    }
}
