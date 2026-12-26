package com.masterchief.v2

import com.masterchief.v2.memory.FollowRules
import com.masterchief.v2.memory.FollowRules.Item
import com.masterchief.v2.memory.FollowRules.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

/** Unfinished business is brought up once, in time, and never holds a secret. */
class FollowRulesTest {
    private val now = LocalDateTime.of(2026, 12, 26, 14, 0)
    private fun item(id: Long, what: String, deadline: String?, tell: LocalDateTime, s: State = State.OPEN) = Item(id, what, "", deadline?.let(LocalDate::parse), tell, s)

    @Test fun `it speaks up early enough to act`() {
        assertEquals(LocalDateTime.of(2027, 1, 21, 10, 0), FollowRules.whenToTell(now, LocalDate.parse("2027-01-24"), null))   // the Drive trash
        assertEquals(LocalDateTime.of(2026, 12, 29, 10, 0), FollowRules.whenToTell(now, LocalDate.parse("2026-12-31"), null))
        assertEquals(LocalDateTime.of(2026, 12, 27, 10, 0), FollowRules.whenToTell(now, LocalDate.parse("2026-12-28"), null))
        assertEquals(now.plusHours(2), FollowRules.whenToTell(now, LocalDate.parse("2026-12-26"), null))
        assertEquals(LocalDateTime.of(2026, 12, 29, 10, 0), FollowRules.whenToTell(now, null, 3))
        assertNull(FollowRules.whenToTell(now, LocalDate.parse("2026-12-20"), null))
        assertNull(FollowRules.whenToTell(now, null, null))
        assertNull(FollowRules.whenToTell(now, null, 500))
    }

    @Test fun `one at a time, the most pressing first, and not after its last day`() {
        val a = item(1, "Parcel should have arrived", null, now.minusHours(3))
        val b = item(2, "Drive trash is emptied", "2026-12-28", now.minusHours(1))
        val gone = item(3, "Trial ends", "2026-12-25", now.minusDays(2))
        val later = item(4, "Passport runs out", "2027-03-01", now.plusDays(40))
        assertEquals(listOf(b), FollowRules.due(listOf(a, b, gone, later), now, 0))
        assertEquals(listOf(a), FollowRules.due(listOf(a, b.copy(state = State.TOLD), gone, later), now, 1))
        assertEquals(emptyList<Item>(), FollowRules.due(listOf(a, b), now, 2))
        assertTrue(FollowRules.late(gone, now)); assertFalse(FollowRules.late(b, now))
    }

    @Test fun `the same matter isn't started twice, even after it was dropped`() {
        val kept = listOf(item(1, "Files in the Google Drive trash will be deleted for good", "2027-01-24", now, State.CLOSED))
        assertFalse(FollowRules.fits("Google Drive trash files deleted for good soon", kept))
        assertTrue(FollowRules.fits("Netflix free trial turns into a paid plan", kept))
    }

    @Test fun `secrets are never noted`() {
        for (s in listOf("Bank password is changed next week", "OTP 482913 expires", "Account 0123456789 needs a top-up", "Wallet recovery phrase must be written down", "", "ok")) assertNull(s, FollowRules.clean(s))
        assertNotNull(FollowRules.clean("Files in the Google Drive trash will be deleted for good"))
        assertNull(FollowRules.day("soon")); assertEquals(LocalDate.of(2027, 1, 24), FollowRules.day("2027-01-24"))
        assertEquals("3 days left", FollowRules.left(LocalDate.parse("2026-12-29"), now.toLocalDate()))
    }
}
