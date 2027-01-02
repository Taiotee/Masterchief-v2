package com.masterchief.v2

import com.masterchief.v2.drive.ParkRules
import com.masterchief.v2.drive.ParkRules.Kind
import com.masterchief.v2.drive.ParkRules.MIN
import com.masterchief.v2.drive.ParkRules.Place
import com.masterchief.v2.drive.ParkRules.Rules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "It's free" is only ever said with proof, and the warning always leaves time to walk back. */
class ParkRulesTest {
    private fun place(name: String = "Town", street: Boolean = false, fee: String? = null, stay: String? = null, access: String? = null, m: Int = 10) = Place(name, street, fee, stay, access, null, null, m)

    @Test fun durations() {
        for ((t, m) in mapOf("2 hours" to 120, "90 min" to 90, "1h30" to 90, "02:00" to 120, "1.5 hr" to 90, "2 hrs 30 mins" to 150, "two hours free" to 120, "1 day" to 1440, "3 hour max stay" to 180)) assertEquals(t, m, ParkRules.minutes(t))
        for (t in listOf("unlimited", "", null, "no", "4 metres")) assertNull(t, ParkRules.minutes(t))
    }

    @Test fun whichOne() {
        assertEquals("Mall", ParkRules.pick(listOf(place("High Street", street = true, m = 5), place("Mall", m = 20)))!!.name)
        assertNull("in a private one beside a public one", ParkRules.pick(listOf(place(access = "private", m = 0), place(m = 30))))
        assertTrue(place(m = 0).inside); assertFalse(place(m = 20).inside); assertFalse("a street", place(street = true, m = 0).inside)
        assertNull("private or too far", ParkRules.pick(listOf(place(access = "private"), place(m = 200), place(street = true, m = 40))))
    }

    @Test fun theMap() {
        assertEquals(Kind.PAID, ParkRules.fromMap(place(fee = "yes")).kind); assertEquals(Kind.FREE, ParkRules.fromMap(place(fee = "no")).kind)
        assertEquals(120, ParkRules.fromMap(place(fee = "no", stay = "2 hours")).freeMin); assertEquals(Kind.UNKNOWN, ParkRules.fromMap(place()).kind)
        assertEquals("a stay limit doesn't make it free", Kind.UNKNOWN, ParkRules.fromMap(place(stay = "2 hours")).kind)
        assertEquals(Kind.PAID, ParkRules.fromMap(place(fee = "Mo-Sa 08:00-18:00")).kind)
    }

    @Test fun freeNeedsProof() {
        val page = "Eagles Car Park. Up to 2 hours £1.50. First 2 hours free on Sundays. Parking is free after 6pm. Free for blue badge holders."
        assertEquals(Kind.LIMITED, ParkRules.fromWeb("LIMITED", 120, null, "First 2 hours free", page, "x.com").kind)
        assertEquals("not on the page", Kind.UNKNOWN, ParkRules.fromWeb("LIMITED", 180, null, "First 3 hours free", page, "x.com").kind)
        assertEquals("another number", Kind.UNKNOWN, ParkRules.fromWeb("LIMITED", 180, null, "First 2 hours free", page, "x.com").kind)
        assertEquals("only some people", Kind.UNKNOWN, ParkRules.fromWeb("FREE", null, null, "Free for blue badge holders", page, "x.com").kind)
        assertEquals("nothing free in it", Kind.UNKNOWN, ParkRules.fromWeb("FREE", null, null, "Eagles Car Park", page, "x.com").kind)
        assertEquals("no quote", Kind.UNKNOWN, ParkRules.fromWeb("FREE", null, null, null, page, "x.com").kind)
        assertEquals("£1.50 for 2 hours", ParkRules.fromWeb("PAID", null, "£1.50 for 2 hours", "Up to 2 hours £1.50", page, "x.com").price)
        assertEquals("a price that isn't there", "", ParkRules.fromWeb("PAID", null, "£9.99", "Up to 2 hours £1.50", page, "x.com").price)
    }

    @Test fun together() {
        val paid = Rules(Kind.PAID, from = "the public map"); val free = Rules(Kind.FREE, from = "x.com"); val two = Rules(Kind.LIMITED, 120, from = "x.com")
        assertEquals("they disagree", Kind.UNKNOWN, ParkRules.both(paid, free).kind); assertEquals(Kind.LIMITED, ParkRules.both(paid, two).kind)
        assertEquals("the shorter one", 90, ParkRules.both(Rules(Kind.LIMITED, 90, from = "map"), two).freeMin); assertEquals(paid, ParkRules.both(paid, Rules(Kind.UNKNOWN)))
        val l = ParkRules.both(Rules(Kind.UNKNOWN, 180, from = "map"), free); assertEquals(Kind.LIMITED, l.kind); assertEquals(180, l.freeMin)
        for (k in Kind.entries) assertTrue(k.name, ParkRules.tell("Mall", Rules(k, 120, from = "x.com"), "15:00").let { it.contains("sign") || k == Kind.PAID })
    }

    @Test fun whatTheInternetSays() {
        val page = "Free parking for customers for up to 2 hours. Maximum stay 90 minutes. Blue badge holders: maximum stay 3 hours. Free parking for customers only."
        val shop = ParkRules.fromWeb("LIMITED", 120, null, "Free parking for customers for up to 2 hours", page, "shop.com")
        assertEquals(Kind.LIMITED, shop.kind); assertTrue("for customers" in ParkRules.tell("Shop", shop, "15:00")); assertTrue("for customers" in ParkRules.tell("Shop", ParkRules.fromWeb("FREE", null, null, "Free parking for customers only", page, "shop.com"), null))
        // a longest stay is timed, but isn't taken for free
        val stay = ParkRules.fromWeb("UNKNOWN", 90, null, "Maximum stay 90 minutes", page, "x.com")
        assertEquals(Kind.UNKNOWN, stay.kind); assertEquals(90, stay.freeMin); assertEquals(stay.freeMin, ParkRules.fromWeb("LIMITED", 90, null, "Maximum stay 90 minutes", page, "x.com").freeMin)
        ParkRules.tell("X", stay, "15:00").let { assertTrue(it, "1 h 30 min" in it && "until about 15:00" in it && "sign" in it && "ree" !in it) }
        assertNull("some drivers", ParkRules.fromWeb("UNKNOWN", 180, null, "Blue badge holders: maximum stay 3 hours", page, "x.com").freeMin)
        assertEquals(Kind.LIMITED, ParkRules.both(ParkRules.fromMap(place(fee = "no")), stay).kind); assertEquals(Kind.PAID, ParkRules.both(ParkRules.fromMap(place(fee = "yes")), stay).kind)
        // a page that couldn't be opened is never enough for "free"
        for (k in listOf("FREE", "LIMITED", "UNKNOWN", null)) assertEquals(k, Kind.UNKNOWN, ParkRules.heard(k, 120, null, "x.com").kind)
        assertEquals(120, ParkRules.heard("LIMITED", 120, null, "x.com").freeMin); assertEquals(Kind.UNKNOWN, ParkRules.heard("PAID", null, "£2", "").kind)
        assertTrue("couldn't open" in ParkRules.tell("X", ParkRules.heard("PAID", null, "£2 an hour", "x.com"), null))
        assertEquals("the map's free isn't cut short by an unchecked page", Kind.FREE, ParkRules.both(ParkRules.fromMap(place(fee = "no")), ParkRules.heard("LIMITED", 120, null, "x.com")).kind)
    }

    @Test fun whatToSearchFor() {
        assertEquals("Mary Arches car park, Exeter", ParkRules.describe("Mary Arches", null, null, "Exeter", null))
        assertEquals("King William Multi-storey, Longbrook Street, Exeter (run by Exeter City Council)", ParkRules.describe("King William Multi-storey", "Shop", "Longbrook Street", "Exeter", "Exeter City Council"))
        assertEquals("the car park at Sainsbury's, Exeter", ParkRules.describe("", "Sainsbury's", null, "Exeter", null))
        assertEquals("the public car park on or just off Howell Road, Exeter", ParkRules.describe("", null, "Howell Road", "Exeter", null))
        assertNull(ParkRules.describe("", null, null, "Exeter", null)); assertNull(ParkRules.describe("Mary Arches", null, null, null, null))
    }

    @Test fun timeToWalkBack() {
        val now = 0L; val end = 120 * MIN
        assertEquals(60 * MIN, ParkRules.lookAt(now, end)); assertEquals(100 * MIN, ParkRules.warnAt(now, end, 3)); assertEquals(88 * MIN, ParkRules.warnAt(now, end, 20))
        assertEquals("already late", 115 * MIN, ParkRules.warnAt(115 * MIN, end, 3))
        assertEquals(112 * MIN, ParkRules.lastCall(100 * MIN, end, 5)); assertNull(ParkRules.lastCall(110 * MIN, end, 5))
        assertEquals(20, ParkRules.walk(1000))
        assertEquals("About 20 minutes of free parking left at Mall. You're about 8 minutes' walk from the car.", ParkRules.warning(0, 20 * MIN, 8, "Mall", true))
        assertTrue(ParkRules.warning(0, 10 * MIN, 9, "", true).endsWith("so go now.")); assertTrue(ParkRules.warning(5 * MIN, 0, 4, "", false).contains("run out"))
    }

    @Test fun untilWhen() {
        assertEquals(16 * 60, ParkRules.until("4", 13 * 60)); assertEquals(16 * 60 + 30, ParkRules.until("until 16:30", 13 * 60)); assertEquals(1440 + 60, ParkRules.until("1am", 23 * 60))
        assertEquals(18 * 60, ParkRules.until("6pm", 10 * 60)); assertNull(ParkRules.until("later", 0)); assertFalse(ParkRules.until("9", 8 * 60) != 9 * 60)
    }

    @Test fun freeIsNotTheSameAsNoLimit() {
        val map = ParkRules.fromMap(place(fee = "no"))
        assertTrue(ParkRules.open(map))
        val t = ParkRules.tell("Morrisons Car Park", map, null)
        assertTrue(t, "no mention of a time limit" in t && "the public map" in t && "check in" in t)
        assertFalse("check in" in ParkRules.tell("Morrisons Car Park", map, null, later = false))
        assertTrue("It looked free" in ParkRules.ask("Morrisons Car Park", 80, 6, free = true))
        // a source that says so, the sign itself, and a known time or price need no second word
        val none = ParkRules.fromMap(place(fee = "no", stay = "unlimited"))
        assertEquals(Kind.FREE, none.kind); assertFalse(ParkRules.open(none)); assertTrue("with no time limit" in ParkRules.tell("X", none, null))
        val page = "Parking is free for everyone. Parking here is free with no time limit."
        assertTrue(ParkRules.open(ParkRules.fromWeb("FREE", null, null, "Parking is free for everyone", page, "x.com")))
        assertFalse(ParkRules.open(ParkRules.fromWeb("FREE", null, null, "free with no time limit", page, "x.com")))
        assertFalse(ParkRules.open(ParkRules.fromWeb("FREE", null, null, "Parking is free for everyone", page, ParkRules.SIGN)))
        assertFalse(ParkRules.open(Rules(Kind.LIMITED, 120))); assertFalse(ParkRules.open(Rules(Kind.PAID))); assertTrue(ParkRules.open(Rules(Kind.UNKNOWN)))
        // the map's silence never beats a limit found elsewhere
        assertEquals(Kind.LIMITED, ParkRules.both(map, Rules(Kind.LIMITED, 120, from = "x.com")).kind)
    }

    @Test fun whereTheMapShowsNoCarPark() {
        val g = listOf(ParkRules.Goal("Corner Shop", "convenience", 15), ParkRules.Goal("City Hospital", "hospital", 0), ParkRules.Goal("Letter Box", "post_box", 2), ParkRules.Goal("Far Mall", "mall", 200))
        assertEquals("City Hospital", ParkRules.goal(g, big = true)?.name); assertEquals("City Hospital", ParkRules.goal(g, big = false)?.name)
        assertNull("the shop beside somebody's home", ParkRules.goal(g.filter { it.name != "City Hospital" }, big = true))
        assertEquals("Corner Shop", ParkRules.goal(g.filter { it.name != "City Hospital" }, big = false)?.name); assertNull(ParkRules.goal(emptyList(), big = false))
        assertEquals("the parking at City Hospital, Exeter", ParkRules.describeSpot("City Hospital", null, "Exeter"))
        assertEquals("street parking or a car park on Howell Road, Exeter", ParkRules.describeSpot(null, "Howell Road", "Exeter")); assertEquals("the parking at Corner Shop, Howell Road, Exeter", ParkRules.describeSpot("Corner Shop", "Howell Road", "Exeter"))
        assertNull(ParkRules.describeSpot(null, null, "Exeter")); assertNull(ParkRules.describeSpot("City Hospital", "Howell Road", null))
    }

    @Test fun whatTheTicketSays() {
        val noon = 12 * 60
        assertEquals(150, ParkRules.ticket("Your parking session at 1234 expires at 14:30", true, noon)); assertEquals(150, ParkRules.ticket("RingGo: session confirmed in Exeter until 02/01/2027 14:30.", false, noon))
        assertEquals(150, ParkRules.ticket("Parking ticket paid. Starts 12:00, ends 2:30pm", false, noon)); assertEquals(150, ParkRules.ticket("Session ends 2:30", true, noon))
        assertEquals("over midnight", 90, ParkRules.ticket("expires 00:30", true, 23 * 60))
        assertNull("over already", ParkRules.ticket("expires at 11:59", true, noon)); assertNull(ParkRules.ticket("Your session expired at 13:00", true, noon)); assertNull(ParkRules.ticket("Your session ends in 10 minutes", true, noon))
        assertNull("an offer, not a ticket", ParkRules.ticket("Half price until 18:00", true, noon)); assertNull("no parking", ParkRules.ticket("Dinner until 14:30?", false, noon)); assertNull("nothing bought", ParkRules.ticket("Parking is a nightmare until 14:30", false, noon))
        assertTrue(ParkRules.seller("RingGo")); assertTrue(ParkRules.seller("com.paybyphone")); assertFalse(ParkRules.seller("WhatsApp"))
    }

    @Test fun howLongIsLeftAndPaidReminder() {
        val t = ParkRules.tell("Mall", Rules(Kind.LIMITED, 120, from = "x.com"), "15:00", left = 110)
        assertTrue(t, "1 h 50 min left, until about 15:00" in t && "remind you" in t)
        assertTrue(ParkRules.pending(Rules(Kind.PAID))); assertFalse(ParkRules.pending(Rules(Kind.LIMITED, 120))); assertEquals(ParkRules.ASK_PAID, ParkRules.askAfter(Rules(Kind.PAID)))
        assertTrue("paid parking" in ParkRules.ask("Mall", 50, 4, paid = true)); assertFalse("rules" in ParkRules.ask("Mall", 50, 4, paid = true))
        assertEquals(ParkRules.FUEL, ParkRules.goal(listOf(ParkRules.Goal("Shell", "fuel", 5)), big = true)?.type)
    }
}
