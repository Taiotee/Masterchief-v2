package com.masterchief.v2.drive

import kotlin.math.ceil

/**
 * What may be said about parking somewhere, and when to warn. A wrong "it's free" costs the user a fine, so free is only
 * said with words from a source to show for it, and anything doubtful sends them to the sign. No Android code:
 * ParkRulesTest checks it on every build.
 */
internal object ParkRules {
    enum class Kind { FREE, LIMITED, PAID, UNKNOWN }
    /** [freeMin]: free time, or the longest stay. [price]: in the source's words. [from]: who says so. */
    data class Rules(val kind: Kind, val freeMin: Int? = null, val price: String = "", val from: String = "", val note: String = "")
    /** A car park or parking street from the map. [meters] from the phone. */
    data class Place(val name: String, val street: Boolean, val fee: String?, val maxstay: String?, val access: String?, val operator: String?, val website: String?, val meters: Int, val charge: String? = null, val covered: Boolean = false) {
        /** In it, or at the mouth of an underground or multi-storey one, where the signal is lost. */
        val inside get() = !street && (meters == 0 || covered && meters <= 50)
    }

    const val MIN = 60_000L
    /** Cameras count from the entrance, and noticing takes a moment: the time is counted from this much earlier. */
    const val EARLY = 5 * MIN

    // ---------------------------------------------------------------- reading tags and words

    /** "2 hours", "1.5 hr", "90 minutes", "1h30", "02:00", "2 days". Null: no limit, or not understood. */
    fun minutes(t: String?): Int? {
        val s = t.orEmpty().lowercase().replace("one", "1").replace("two", "2").replace("three", "3").replace("four", "4").replace("half an hour", "30 min").replace("an hour", "1 hour").trim()
        Regex("^(\\d{1,2}):(\\d{2})$").find(s)?.let { return (it.groupValues[1].toInt() * 60 + it.groupValues[2].toInt()).takeIf { m -> m > 0 } }
        var sum = 0.0; var hit = false
        for (m in Regex("(\\d+(?:\\.\\d+)?)\\s*-?\\s*(days?|hours?|hrs?|hr|h|minutes?|mins?|min|m)(?![a-z])").findAll(s)) {
            val n = m.groupValues[1].toDouble(); hit = true
            sum += when (m.groupValues[2][0]) { 'd' -> n * 1440; 'h' -> n * 60; else -> n }
            if (Regex("(\\d+)h(\\d{2})\\b").find(s)?.also { x -> sum = x.groupValues[1].toDouble() * 60 + x.groupValues[2].toDouble() } != null) break
        }
        return if (hit) sum.toInt().takeIf { it in 5..20_160 } else null
    }

    /** The one the user is most likely in: a car park they're in or next to, before a street. Private ones aren't theirs to be told about. */
    private val PRIVATE = setOf("private", "no", "permit", "employees", "residents")
    fun pick(all: List<Place>): Place? = if (all.any { it.inside && it.access in PRIVATE } && all.none { it.inside && it.access !in PRIVATE }) null
        else all.filter { it.access !in PRIVATE && it.meters <= if (it.street) 25 else 70 }
        .minByOrNull { it.meters + (if (it.street) 40 else 0) - (if (it.name.isNotBlank()) 15 else 0) }

    fun fromMap(p: Place): Rules {
        val stay = minutes(p.maxstay)
        val by = "the public map"
        return when {
            p.fee == null -> if (stay != null) Rules(Kind.UNKNOWN, stay, from = by, note = "longest stay ${span(stay)}") else Rules(Kind.UNKNOWN)
            p.fee == "no" -> if (stay != null) Rules(Kind.LIMITED, stay, from = by)
                else Rules(Kind.FREE, from = by, note = if (p.maxstay?.trim()?.lowercase() in setOf("no", "none", "unlimited")) NO_LIMIT else "")
            p.fee == "yes" -> Rules(Kind.PAID, price = p.charge.orEmpty().take(60), from = by)
            else -> Rules(Kind.PAID, from = by, note = "at some times only: ${p.fee.take(60)}")   // e.g. "Mo-Sa 08:00-18:00"
        }
    }

    // ---------------------------------------------------------------- the web, with proof

    private fun flat(t: String) = t.lowercase().replace(Regex("[^\\p{L}\\p{N}£$€.]+"), " ").trim()
    /** Are these really the source's words? */
    fun quoted(quote: String, source: String) = flat(quote).let { it.length >= 8 && it in flat(source) }

    private val FREE = Regex("\\bfree\\b|no charge|without charge|free of charge", RegexOption.IGNORE_CASE)
    private val NOT_FREE = Regex("\\bnot free\\b|free (?:wi-?fi|delivery|entry|app|to download)|no free|blue badge|disabled|electric|\\bev\\b|charging|members?|permit", RegexOption.IGNORE_CASE)

    private val STAY = Regex("max(?:imum)?\\.? (?:\\w+ )?(?:stay|parking|time|period)|longest stay|(?:stay|parking) (?:is )?(?:limited|restricted) to|(?:time|stay|parking) limit|no longer than|no more than|max\\b", RegexOption.IGNORE_CASE)
    private val SHOPPERS = Regex("\\bcustomers?\\b|\\bshoppers?\\b|\\bpurchase|\\bspend", RegexOption.IGNORE_CASE)
    private const val CUSTOMERS = "for customers"

    /** What the AI read on a page, kept only as far as its quote carries it. [source]: the page's text. */
    fun fromWeb(kind: String?, minutes: Int?, price: String?, quote: String?, source: String, host: String): Rules {
        val q = quote.orEmpty()
        if (!quoted(q, source)) return Rules(Kind.UNKNOWN)
        return when (kind?.uppercase()) {
            "PAID" -> Rules(Kind.PAID, price = price.orEmpty().take(80).takeIf { p -> Regex("\\d+(?:\\.\\d+)?").findAll(p).all { it.value in source } }.orEmpty(), from = host)
            "LIMITED" -> { val m = minutes(q); if (m != null && FREE.containsMatchIn(q) && !NOT_FREE.containsMatchIn(q) && (minutes == null || minutes == m)) Rules(Kind.LIMITED, m, from = host, note = if (SHOPPERS.containsMatchIn(q)) CUSTOMERS else "") else stay(q, minutes, host) }
            "FREE" -> if (FREE.containsMatchIn(q) && !NOT_FREE.containsMatchIn(q) && minutes(q) == null) Rules(Kind.FREE, from = host, note = if (UNLIMITED.containsMatchIn(q)) NO_LIMIT else if (SHOPPERS.containsMatchIn(q)) CUSTOMERS else "") else Rules(Kind.UNKNOWN)
            else -> stay(q, minutes, host)
        }
    }

    /** "Maximum stay 2 hours": worth timing, but it doesn't say that it's free. */
    private fun stay(q: String, minutes: Int?, host: String): Rules {
        val m = minutes(q)
        return if (m != null && STAY.containsMatchIn(q) && !NOT_FREE.containsMatchIn(q) && (minutes == null || minutes == m)) Rules(Kind.UNKNOWN, m, from = host, note = "the longest stay is ${span(m)}, according to $host")
            else Rules(Kind.UNKNOWN)
    }

    /** Google's answer names a page that couldn't be opened to check. Paid may be said, with that; free never is, only what the page seems to say. */
    fun heard(kind: String?, minutes: Int?, price: String?, site: String): Rules {
        val m = minutes?.takeIf { it in 5..20_160 }
        if (site.isBlank()) return Rules(Kind.UNKNOWN)
        return when (kind?.uppercase()) {
            "PAID" -> Rules(Kind.PAID, price = price.orEmpty().take(80), from = site, note = "though I couldn't open the page to check")
            "LIMITED" -> if (m == null) Rules(Kind.UNKNOWN) else Rules(Kind.UNKNOWN, m, note = "$site seems to say ${span(m)} free, but I couldn't open the page to check")
            "FREE" -> Rules(Kind.UNKNOWN, note = "$site seems to say it's free, but I couldn't open the page to check")
            else -> if (m == null) Rules(Kind.UNKNOWN) else Rules(Kind.UNKNOWN, m, note = "$site seems to say ${span(m)} at most, but I couldn't open the page to check")
        }
    }

    /** How to ask for a car park: its name, the shop it belongs to, or the street it's on. Null: nothing to search for. */
    fun describe(name: String, near: String?, road: String?, town: String?, operator: String?): String? {
        val t = town.orEmpty().trim(); val r = road.orEmpty().trim(); val n = name.trim()
        if (t.isEmpty()) return null
        val what = when {
            n.isNotEmpty() -> if (Regex("park|parking|multi", RegexOption.IGNORE_CASE).containsMatchIn(n)) n else "$n car park"
            !near.isNullOrBlank() -> "the car park at $near"
            r.isNotEmpty() -> "the public car park on or just off $r"
            else -> return null
        }
        return listOfNotNull(what, r.takeIf { it.isNotEmpty() && it !in what }, t.takeIf { it !in what }).joinToString(", ") + (if (operator.isNullOrBlank()) "" else " (run by $operator)")
    }

    /** Something with a name that people drive to. [meters]: 0 = the car stands on its grounds. [type]: the map's word for it. */
    data class Goal(val name: String, val type: String, val meters: Int)
    /** Filling up isn't parking. */
    const val FUEL = "fuel"
    private val BIG = setOf("supermarket", "mall", "department_store", "doityourself", "furniture", "garden_centre", "wholesale", "retail", "hospital", "clinic", "cinema", "theatre", "university", "college",
        "library", "community_centre", "sports_centre", "fitness_centre", "stadium", "ice_rink", "swimming_pool", "water_park", "station", "attraction", "museum", "zoo", "theme_park", "gallery", "marketplace", "events_venue", "conference_centre", FUEL)
    /** Named on the map, but nobody's reason to drive somewhere, or it says nothing about the parking. */
    private val NOT = setOf("parking", "parking_space", "parking_entrance", "post_box", "bench", "atm", "telephone", "charging_station", "bicycle_parking", "taxi", "bus_station", "recycling", "waste_basket",
        "information", "artwork", "garden", "track", "pitch", "playground", "crossing", "level_crossing", "switch", "signal", "rail", "platform", "residential", "farmland", "grass", "forest", "meadow")

    /** What the parking probably belongs to, when the map shows none there. [big]: only large places, never the corner shop next to somebody's home. */
    fun goal(all: List<Goal>, big: Boolean): Goal? = all.filter { it.name.length >= 3 && it.type !in NOT && (!big || it.type in BIG) && it.meters <= (if (it.type in BIG) 80 else 40) }
        .minByOrNull { it.meters + (if (it.type in BIG) 0 else 30) }

    /** How to ask about a place where the map shows no car park: by what is there, else by the street. Null: nothing to search for. */
    fun describeSpot(goal: String?, road: String?, town: String?): String? {
        val t = town.orEmpty().trim(); val r = road.orEmpty().trim()
        if (t.isEmpty() || (goal.isNullOrBlank() && r.isEmpty())) return null
        val what = if (!goal.isNullOrBlank()) "the parking at $goal" else "street parking or a car park on $r"
        return listOfNotNull(what, r.takeIf { it.isNotEmpty() && it !in what }, t.takeIf { it !in what }).joinToString(", ")
    }

    /** Map and web together. When they contradict each other about being free, neither is believed. */
    fun both(map: Rules, web: Rules): Rules = when {
        web.kind == Kind.UNKNOWN -> when {
            // a stay limit someone vouches for goes with the map's "free"
            map.kind == Kind.FREE && web.freeMin != null && web.from.isNotBlank() -> Rules(Kind.LIMITED, web.freeMin, from = "${map.from} and ${web.from}")
            map.kind == Kind.UNKNOWN -> Rules(Kind.UNKNOWN, listOfNotNull(map.freeMin, web.freeMin).minOrNull(), from = web.from.ifBlank { map.from }, note = web.note.ifBlank { map.note })
            else -> map
        }
        map.kind == Kind.UNKNOWN -> web.copy(freeMin = web.freeMin ?: map.freeMin.takeIf { web.kind == Kind.FREE }, kind = if (web.kind == Kind.FREE && map.freeMin != null) Kind.LIMITED else web.kind)
        map.kind == Kind.PAID && web.kind == Kind.FREE || map.kind == Kind.FREE && web.kind == Kind.PAID ->
            Rules(Kind.UNKNOWN, note = "${if (map.kind == Kind.FREE) map.from else web.from} says it's free, ${if (map.kind == Kind.PAID) map.from else web.from} says it's paid")
        map.kind == Kind.LIMITED && web.kind == Kind.LIMITED -> if ((map.freeMin ?: 0) < (web.freeMin ?: 0)) map else web
        map.kind == Kind.LIMITED && web.kind == Kind.FREE -> map
        else -> web
    }

    /** "Free" seldom says for how long: only words that say so rule a time limit out. */
    const val NO_LIMIT = "no time limit"
    private val UNLIMITED = Regex("no (?:time|stay|maximum|parking time) (?:limit|restriction|stay)|\\bunlimited (?:free )?(?:parking|stay|time)|without (?:a |any )?time limit|as long as you (?:like|want)", RegexOption.IGNORE_CASE)
    const val SIGN = "the sign"
    /** There may still be a time limit nobody has told the user about, so they get a word later. */
    /** Something may still run out without a time known for it: a limit nobody mentions, or a ticket. */
    fun pending(r: Rules) = open(r) || r.kind == Kind.PAID
    fun open(r: Rules) = r.kind == Kind.UNKNOWN || r.kind == Kind.FREE && r.from != SIGN && r.note != NO_LIMIT

    // ---------------------------------------------------------------- telling

    fun span(min: Int): String = when {
        min < 60 -> "$min minutes"
        min % 1440 == 0 -> if (min == 1440) "1 day" else "${min / 1440} days"
        min % 60 == 0 -> if (min == 60) "1 hour" else "${min / 60} hours"
        else -> "${min / 60} h ${min % 60} min"
    }

    /** [later]: whether the check-in will come. */
    fun tell(name: String, r: Rules, until: String?, later: Boolean = true, left: Int? = null): String {
        val at = if (name.isBlank()) "where you've parked" else name
        return when (r.kind) {
            Kind.FREE -> if (open(r)) "According to ${r.from}, it's free at $at${if (r.note == CUSTOMERS) " $CUSTOMERS" else ""}, but there's no mention of a time limit. Check the sign for one, and tell me if there is." + (if (later) " I'll check in with you too." else "")
                else "It looks free at $at with no time limit, according to ${r.from}. Have a quick look at the sign to be sure."
            Kind.LIMITED -> "Free for ${span(r.freeMin ?: 0)} at $at${if (r.note == CUSTOMERS) " $CUSTOMERS" else ""}, according to ${r.from}. ${if (until == null) "I'm timing it" else if (left != null && left > 0) "You have about ${span(left)} left, until about $until" else "That's until about $until"}. I'll remind you before it runs out, in time to walk back. Check the sign to be sure."
            Kind.PAID -> "This is paid parking: $at, according to ${r.from}${if (r.price.isNotBlank()) " (${r.price})" else ""}${if (r.note.isNotBlank()) ", ${r.note}" else ""}. If your parking app or a text says until when, I'll time it from that. Otherwise tell me, and I'll remind you before it runs out."
            Kind.UNKNOWN -> "I can't confirm the rules at $at${if (r.note.isNotBlank()) " (${r.note})" else ""}, so have a glance at the sign." +
                (if (r.freeMin != null && until != null) " To be safe I'm timing ${span(r.freeMin)}, until about $until, and I'll warn you in time to walk back." else if (later) " I'll check in with you in case there's a limit." else "")
        }
    }

    // ---------------------------------------------------------------- timing

    /** When the rules or the time limit are unknown: before the shortest usual limit of an hour and a half is up. */
    const val ASK = 80 * MIN
    /** Paid, and nothing said until when: before the shortest usual ticket of an hour is up. */
    const val ASK_PAID = 50 * MIN
    fun askAfter(r: Rules) = if (r.kind == Kind.PAID) ASK_PAID else ASK
    fun ask(name: String, min: Int, walkMin: Int?, free: Boolean = false, paid: Boolean = false) = "You've been parked${if (name.isBlank()) "" else " at $name"} for about ${span(min)}. " +
        (if (paid) "It's paid parking, so check your time isn't running out." else if (free) "It looked free, but I found no mention of a time limit, and many free car parks have one." else "I couldn't confirm the rules there, and many car parks have a time limit.") +
        if (walkMin != null && walkMin > 1) " You're about $walkMin minutes' walk from the car." else ""

    /** Minutes on foot over [meters] as the crow flies: streets bend, and nobody strides the whole way. */
    fun walk(meters: Int) = ceil(meters * 1.35 / 70.0).toInt()

    /** When to look how far away the user is, and when to warn them, before [end]. */
    fun lookAt(now: Long, end: Long) = maxOf(now + MIN, end - 60 * MIN)
    fun warnAt(now: Long, end: Long, walkMin: Int) = maxOf(now, end - maxOf(20, walkMin + 12) * MIN)
    /** The last call: only when the first one left more than a few minutes. */
    fun lastCall(now: Long, end: Long, walkMin: Int): Long? = (end - (walkMin + 3) * MIN).takeIf { it > now + 4 * MIN }

    fun warning(now: Long, end: Long, walkMin: Int?, name: String, free: Boolean): String {
        val left = ((end - now) / MIN).toInt()
        val what = if (free) "free parking" else "parking"
        val at = if (name.isBlank()) "" else " at $name"
        if (left <= 0) return "Your $what$at has run out. ${if (walkMin != null && walkMin > 1) "You're about $walkMin minutes from the car." else "Time to move the car."}"
        val walk = if (walkMin == null || walkMin <= 1) "" else " You're about $walkMin minutes' walk from the car" + if (walkMin + 3 >= left) ", so go now." else "."
        return "About $left ${if (left == 1) "minute" else "minutes"} of $what left$at.$walk"
    }

    private val SELLER = Regex("ring ?go|pay ?by ?phone|just ?park|mi ?permit|apcoa|\\bsaba\\b|\\bncp\\b|your ?parking ?space|park ?mobile|easy ?park|connect ?cashless|\\bparking\\b", RegexOption.IGNORE_CASE)
    private val ENDS = Regex("\\b(?:until|till|expires?|expiring|ends?|ending|valid to|finish(?:es)?)\\b[^\\n]{0,40}?\\b(\\d{1,2}):(\\d{2})(?::\\d{2})?\\s*(am|pm)?", RegexOption.IGNORE_CASE)
    private val BOUGHT = Regex("session|ticket|confirm|booked|booking|paid|payment|expir", RegexOption.IGNORE_CASE)
    fun seller(app: String) = SELLER.containsMatchIn(app)
    /** Minutes from now until the time a parking app or its text says was paid for. Null: it doesn't say so. [minuteNow]: of the day. */
    fun ticket(text: String, fromApp: Boolean, minuteNow: Int): Int? {
        if (!BOUGHT.containsMatchIn(text) || !fromApp && !SELLER.containsMatchIn(text)) return null
        val m = ENDS.find(text) ?: return null
        var h = m.groupValues[1].toInt(); val min = m.groupValues[2].toInt(); val ap = m.groupValues[3].lowercase()
        if (h > 23 || min > 59) return null
        if (ap == "pm" && h < 12) h += 12
        if (ap == "am" && h == 12) h = 0
        // "2:30" in the afternoon; "02:30" is the night
        if (ap.isEmpty() && m.groupValues[1].length == 1 && h * 60 + min <= minuteNow) h += 12
        return ((h * 60 + min - minuteNow + 1440) % 1440).takeIf { it in 5..720 }
    }

    /** "until 4", "till 16:30": the next time the clock shows that. [minuteNow] and the answer are minutes of the day; the answer may run past midnight. */
    fun until(t: String?, minuteNow: Int): Int? {
        val m = Regex("(\\d{1,2})(?:[:.](\\d{2}))?\\s*(am|pm)?", RegexOption.IGNORE_CASE).find(t.orEmpty()) ?: return null
        var h = m.groupValues[1].toInt(); val min = m.groupValues[2].toIntOrNull() ?: 0; val ap = m.groupValues[3].lowercase()
        if (h > 23 || min > 59) return null
        if (ap == "pm" && h < 12) h += 12
        if (ap == "am" && h == 12) h = 0
        var at = h * 60 + min
        if (ap.isEmpty() && h in 1..11 && at <= minuteNow) at += 720
        if (at <= minuteNow) at += 1440
        return at.takeIf { it - minuteNow <= 1440 }
    }
}
