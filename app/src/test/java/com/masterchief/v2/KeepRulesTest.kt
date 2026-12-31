package com.masterchief.v2

import com.masterchief.v2.storage.CardRules.Kind
import com.masterchief.v2.storage.KeepRules
import com.masterchief.v2.storage.KeepRules.Item
import com.masterchief.v2.storage.KeepRules.Shot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

/** Looking after the storage by itself: when, what goes, what never goes, and that things which belong together are filed together. */
class KeepRulesTest {
    private val gb = 1L shl 30; private val mb = 1L shl 20

    @Test fun whenThereIsWork() {
        val h = 3_600_000L
        assertTrue(KeepRules.due(21 * h, 0, 0, false, false)); assertFalse(KeepRules.due(19 * h, 0, 0, false, false))
        assertTrue(KeepRules.due(4 * h, 0, 0, true, false)); assertTrue(KeepRules.due(h, 0, 0, false, true)); assertFalse("stopped by the user", KeepRules.due(21 * h, 0, 22 * h, true, true))
        val t = 105 * gb
        assertEquals(0L, KeepRules.need(30 * gb, t, 0)); assertEquals("the user's phone", 21 * gb - 3 * gb, KeepRules.need(3 * gb, t, 0))
        assertTrue("fills fast: sooner and more", KeepRules.need(18 * gb, t, 3 * gb) > KeepRules.need(15 * gb, t, 0)); assertTrue(KeepRules.need(gb, t, 50 * gb) <= t * 3 / 10)
    }

    @Test fun howFastItFills() {
        assertEquals(0L, KeepRules.perDay(listOf(1L to 9 * gb))); assertEquals(0L, KeepRules.perDay(listOf(1L to 9 * gb, 2L to 8 * gb)))
        assertEquals("a clean-up in between", gb, KeepRules.perDay(listOf(1L to 20 * gb, 4L to 17 * gb, 5L to 30 * gb, 7L to 27 * gb)))
        assertTrue(KeepRules.forecast(10 * gb, gb).contains("10 days")); assertEquals("", KeepRules.forecast(10 * gb, mb)); assertTrue(KeepRules.forecast(70 * gb, gb).contains("10 weeks"))
    }

    private fun pick(l: List<Item>, need: Long, back: Map<Kind, Int> = emptyMap(), critical: Boolean = false) = KeepRules.choose(l, need, back, critical).map { it.rel }

    @Test fun theLeastMissedFirst() {
        val l = listOf(Item("photo", Kind.PHOTOS, 5 * mb, 900), Item("mum", Kind.PHOTOS, 5 * mb, 900, people = true), Item("film", Kind.VIDEOS, 800 * mb, 400), Item("new film", Kind.VIDEOS, 900 * mb, 3),
            Item("shot", Kind.SCREENSHOTS, mb, 400), Item("song", Kind.MUSIC, 5 * mb, 400))
        assertEquals(listOf("film"), pick(l, 100 * mb)); assertEquals(emptyList<String>(), pick(l, 0))
        assertEquals("people last, new ones never", listOf("film", "shot", "song", "photo", "mum"), pick(l, 100 * gb))
        val two = listOf(Item("film", Kind.VIDEOS, 100 * mb, 100), Item("file", Kind.DOWNLOADS, 60 * mb, 100))
        assertEquals("film", pick(two, mb)[0].let { pick(two, 200 * mb, mapOf(Kind.DOWNLOADS to 3)) }[0])
        assertEquals("last week's, when it's nearly full", listOf("w"), pick(listOf(Item("w", Kind.VIDEOS, mb, 8)), mb, critical = true))
        assertTrue(KeepRules.junk("app.APK")); assertFalse(KeepRules.junk("a.pdf"))
    }

    @Test fun aTripIsNeverSplit() {
        val l = (1..5).map { Item("t$it", Kind.PHOTOS, 5 * mb, 500 + it, people = it == 3, set = "trip") } + Item("other", Kind.PHOTOS, 5 * mb, 60) + Item("clip", Kind.VIDEOS, mb, 500, set = "trip")
        assertEquals("the clip alone is enough", listOf("clip"), pick(l, mb))
        assertEquals(setOf("clip", "t1", "t2", "t3", "t4", "t5"), pick(l, 3 * mb).toSet())
    }

    @Test fun privateThingsStay() {
        for ((n, t) in listOf("scan0001.pdf" to "HM Passport Office", "a.pdf" to "Your account number 12345678 and sort code", "Bank_Statement_May.pdf" to "", "x.jpg" to "4111 1111 1111 1111 valid thru",
            "letter.pdf" to "Dear Ms Smith, thank you for coming to see us on Tuesday about your application. We will write again. Yours sincerely, A. Jones", "p60-2024.pdf" to "", "bill.jpg" to "Amount due: 45.10"))
            assertTrue(n, KeepRules.private(n, t))
        for ((n, t) in listOf("IMG20250712_101010.jpg" to "EXIT 12", "Biology notes.pdf" to "The cell is the unit of life", "recipe.pdf" to "Preheat the oven", "holiday.mp4" to "", "meme.png" to "when you billed it"))
            assertFalse(n, KeepRules.private(n, t))
    }

    @Test fun whereItBelongs() {
        assertEquals("Photos/2025/2025-07 July/IMG20250712101010.jpg", KeepRules.file("DCIM/Camera/IMG20250712101010.jpg", Kind.PHOTOS, 2026, 1))
        assertEquals("videos beside the photos", "Photos/2025/2025-07 July/VID_20250712_1.mp4", KeepRules.file("DCIM/Camera/VID_20250712_1.mp4", Kind.VIDEOS, 2026, 1))
        assertEquals("Photos/2025/2025-07-12 Devon/a.jpg", KeepRules.file("DCIM/Camera/a.jpg", Kind.PHOTOS, 2025, 7, event = "2025/2025-07-12 Devon"))
        assertEquals("their own album", "Photos/Albums/Garden/a.jpg", KeepRules.file("Pictures/Garden/a.jpg", Kind.PHOTOS, 2025, 7, event = "2025/x"))
        assertEquals("Screenshots/2024/Screenshot_2024-03-05-10-10.png", KeepRules.file("DCIM/Screenshots/Screenshot_2024-03-05-10-10.png", Kind.SCREENSHOTS, 2026, 1))
        assertEquals("Documents/Study/a.pdf", KeepRules.file("Download/a.pdf", Kind.DOWNLOADS, 2025, 1, paper = "Study")); assertEquals("Documents/Club/a.pdf", KeepRules.file("Documents/Club/a.pdf", Kind.DOCUMENTS, 2025, 1))
        assertEquals("Documents/Books/a.epub", KeepRules.file("Download/a.epub", Kind.DOWNLOADS, 2025, 1)); assertEquals("Downloads/Zip files/a.zip", KeepRules.file("Download/a.zip", Kind.DOWNLOADS, 2025, 1))
        assertEquals("not a date", 2026 to 1, KeepRules.month("20251399.jpg", 2026, 1)); assertEquals(2025 to 7, KeepRules.month("IMG-20250712-WA0001.jpg", 2026, 1))
        assertEquals("Study", KeepRules.topic("Biology lecture 3.pdf", "")); assertEquals("Travel", KeepRules.topic("doc1.pdf", "Boarding pass. Flight BA1. Passenger")); assertEquals("Other", KeepRules.topic("abc.pdf", "hello there"))
    }

    @Test fun andBackAgain() {
        assertEquals(Kind.VIDEOS, KeepRules.filed("Photos/2025/2025-07 July/a.mp4")); assertEquals(Kind.PHOTOS, KeepRules.filed("Photos/Albums/Garden/a.jpg")); assertEquals(Kind.DOWNLOADS, KeepRules.filed("Downloads/Other/a.bin"))
        assertEquals("a camera that saves to the card", Kind.PHOTOS, KeepRules.filed("DCIM/Camera/a.jpg")); assertEquals(null, KeepRules.filed("Android/data/x")); assertEquals(null, KeepRules.filed("Spartan backup/DCIM/a.jpg"))
        assertEquals("Pictures/2025/x/a.jpg", KeepRules.home("Photos/2025/x/a.jpg")); assertEquals("Movies/Garden/a.mp4", KeepRules.home("Photos/Albums/Garden/a.mp4")); assertEquals("Download/Other/a.bin", KeepRules.home("Downloads/Other/a.bin"))
    }

    @Test fun papersThatBelongTogether() {
        val s = KeepRules.sets(listOf("Biology module 1 notes.pdf", "Biology_module_2_slides.pptx", "biology module exam.docx", "Report v1.docx", "Report final.docx", "Report.pdf", "Menu.pdf", "scan 1.pdf", "scan 2.pdf"))
        assertEquals("Biology module", s["Biology module 1 notes.pdf"]); assertEquals("Biology module", s["Biology_module_2_slides.pptx"]); assertEquals("Biology module", s["biology module exam.docx"])
        assertEquals("Report", s["Report v1.docx"]); assertEquals("Report", s["Report.pdf"]); assertEquals(null, s["Menu.pdf"]); assertEquals("says nothing", null, s["scan 1.pdf"])
        assertEquals("the set decides, not the odd one out", "Study", KeepRules.topic(listOf("Biology lecture.pdf" to "exam revision", "Biology order.pdf" to "", "Biology module.pdf" to "")))
    }

    @Test fun trips() {
        fun at(month: Int, day: Int, hour: Int = 12) = LocalDateTime.of(2025, month, day, hour, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val home = (1..60).map { Shot(at(1 + it % 6, 1 + it % 27), listOf("High Street", "Hometown", "Homeshire", "England", "United Kingdom")) }
        val trip = (0 until 20).map { Shot(at(7, 12 + it % 3, 9 + it % 8), listOf("Beach Road $it", if (it % 2 == 0) "Exeter" else "Torquay", "Devon", "England", "United Kingdom")) }
        val party = (0 until 30).map { Shot(at(8, 20, 1 + it % 20), emptyList()) }
        val e = KeepRules.events(home + trip + party, ZoneOffset.UTC)
        assertEquals(listOf("2025/2025-07-12 Devon", "2025/2025-08-20"), e.map { it.folder })
        assertEquals("a video of that day without a place", "2025/2025-07-12 Devon", KeepRules.event(e, at(7, 13, 23))); assertEquals("", KeepRules.event(e, at(7, 20))); assertEquals("", KeepRules.event(e, at(3, 3)))
        assertEquals("too little to go by", emptyList<Any>(), KeepRules.events(trip.take(15), ZoneOffset.UTC))
    }
}
