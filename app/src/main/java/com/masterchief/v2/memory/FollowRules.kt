package com.masterchief.v2.memory

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit

/**
 * Unfinished business Spartan keeps an eye on by itself ("the files moved to the Drive trash go for good on 24 January"):
 * what may be noted, and when to bring it up. Each is mentioned once, in time to do something. No Android code, so
 * FollowRulesTest checks these rules on every build.
 */
internal object FollowRules {

    enum class State { OPEN, TOLD, CLOSED }
    /** [deadline]: the last day to act, if there is one. [tell]: when to bring it up. */
    data class Item(val id: Long, val what: String, val why: String, val deadline: LocalDate?, val tell: LocalDateTime, val state: State = State.OPEN)

    const val MAX_OPEN = 40
    const val MAX_A_DAY = 2
    private val MORNING = LocalTime.of(10, 0)

    /** Never kept, whatever the reason: they don't belong in a note that shows up in a notification. */
    private val SECRET = Regex("password|passcode|\\bpins?\\b|\\botp\\b|one[- ]time code|verification code|recovery phrase|seed phrase|private key|api key|\\bcvv\\b|card number|\\b\\d{6,}\\b", RegexOption.IGNORE_CASE)

    fun clean(t: String?): String? = t.orEmpty().replace(Regex("\\s+"), " ").trim().take(160).takeIf { it.length >= 6 && !SECRET.containsMatchIn(it) }

    fun day(t: String?): LocalDate? = runCatching { LocalDate.parse(t.orEmpty().trim().take(10)) }.getOrNull()

    /** With a last day: early enough to act (three days before a far one, the day before a near one). Without: after [days]. Null = nothing to wait for. */
    fun whenToTell(now: LocalDateTime, deadline: LocalDate?, days: Int?): LocalDateTime? {
        val today = now.toLocalDate()
        if (deadline != null) {
            val left = ChronoUnit.DAYS.between(today, deadline)
            if (left < 0 || left > 400) return null
            val at = deadline.minusDays(when { left >= 10 -> 3L; left >= 4 -> 2L; left >= 1 -> 1L; else -> 0L }).atTime(MORNING)
            return if (at > now) at else now.plusHours(2)
        }
        val d = days ?: return null
        return if (d in 1..120) today.plusDays(d.toLong()).atTime(MORNING) else null
    }

    private val FILLER = setOf("the", "a", "an", "to", "of", "in", "on", "for", "and", "that", "is", "are", "will", "be", "from", "your", "user", "user's", "their", "with", "it", "about", "check", "whether")
    private fun words(t: String) = t.lowercase().split(Regex("[^\\p{L}\\p{N}']+")).filter { it.length > 1 && it !in FILLER }.toSet()

    /** The same matter in other words. */
    fun same(a: String, b: String): Boolean {
        val x = words(a); val y = words(b)
        if (x.isEmpty() || y.isEmpty()) return a.equals(b, true)
        return x.intersect(y).size >= 0.7 * minOf(x.size, y.size) && x.intersect(y).size >= minOf(2, x.size, y.size)
    }

    /** Can this be noted next to what's already kept? Something already brought up or dropped isn't started again. */
    fun fits(what: String, kept: List<Item>) = kept.count { it.state == State.OPEN } < MAX_OPEN && kept.none { same(it.what, what) }

    /** What to bring up now, the most pressing first. */
    fun due(items: List<Item>, now: LocalDateTime, toldToday: Int): List<Item> =
        items.filter { it.state == State.OPEN && it.tell <= now && !late(it, now) }
            .sortedWith(compareBy<Item> { it.deadline ?: LocalDate.MAX }.thenBy { it.tell }).take((MAX_A_DAY - toldToday).coerceIn(0, 1))

    /** Its last day is over, so there's nothing left to act on. */
    fun late(i: Item, now: LocalDateTime) = i.deadline != null && i.deadline < now.toLocalDate()

    fun left(deadline: LocalDate?, today: LocalDate): String = when (val n = deadline?.let { ChronoUnit.DAYS.between(today, it) }) {
        null -> ""; 0L -> "today is the last day"; 1L -> "until tomorrow"; else -> "$n days left"
    }
}
