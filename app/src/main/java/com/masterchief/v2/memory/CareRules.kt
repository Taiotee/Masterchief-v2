package com.masterchief.v2.memory

import com.masterchief.v2.conversation.SharedChat
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Cortana bringing something up because she cares about it, not because an alarm went off. The AI decides what, if anything;
 * these are the bounds it can't talk its way out of: how often, what is never touched, that she can always say truly how she
 * knows, and that she states no time, price or number she wasn't given. No Android code: CareRulesTest checks it on every build.
 */
internal object CareRules {

    /** One thing she may know. [from] is written by Spartan, never by the AI: it is what "how do you know that?" is answered with. */
    data class Fact(val id: String, val from: String, val text: String, val private: Boolean = false)

    enum class End { WAITING, ANSWERED, IGNORED, UNWANTED }
    data class Said(val id: Long, val time: Long, val about: String, val text: String, val how: String, val end: End = End.WAITING)
    /** Something to come back to at its moment. */
    data class Later(val id: Long, val about: String, val how: String, val at: LocalDateTime, val until: LocalDateTime)

    private const val HOUR = 3_600_000L
    const val DAY = 24 * HOUR
    const val MAX_LATER = 30

    // ---------------------------------------------------------------- how often

    /** How she reads the answers so far. Unanswered for a day = ignored. */
    fun settled(all: List<Said>, now: Long) = all.map { if (it.end == End.WAITING && now - it.time > DAY) it.copy(end = End.IGNORED) else it }

    /** Hours to leave between two of them: longer with every one in a row that wasn't answered. Null = never ("Urgent only"). */
    fun pause(all: List<Said>, level: String, now: Long): Long? {
        if (level == "urgent") return null
        val cold = settled(all, now).filter { it.end != End.WAITING }.reversed().takeWhile { it.end == End.IGNORED || it.end == End.UNWANTED }.size
        val base = if (level == "chatty") 7L else 20L
        return base + when { cold >= 6 -> 6 * 24L; cold >= 4 -> 3 * 24L; cold >= 2 -> 24L; else -> 0L }
    }

    /** May she speak now? [lastNudge]: when an alert last went out; two things at once is one too many. */
    fun mayTalk(all: List<Said>, level: String, now: Long, lastNudge: Long): Boolean {
        val p = pause(all, level, now) ?: return false
        return all.none { now - it.time < p * HOUR } && now - lastNudge > 40 * 60_000L
    }

    // ---------------------------------------------------------------- what is left alone

    private val I = RegexOption.IGNORE_CASE
    /** Health and money: not taken from messages, email or notifications. What the user told her is another matter. */
    private val TENDER = Regex(
        "\\b(?:hospital|clinic|doctor|gp surgery|surgery|nurse|patient|diagnos\\w*|biopsy|scan result|test results?|blood test|prescription|pharmacy|medication|therapy|therapist|counsell\\w*|depress\\w*|hiv|sti|cancer|tumou?r|pregnan\\w*|miscarr\\w*|abortion|" +
            "loan|debt|overdraft|overdue|arrears|salary|payslip|wages|payroll|balance|debit(?:ed)?|credit(?:ed)?|transfer(?:red)?|bank|bailiff|court|solicitor|benefits?|divorce|funeral|police|dating|tinder|grindr|bumble|hinge)\\b|[£$€₦]\\s?\\d", I)
    private val JUNK = Regex("\\b(?:unsubscribe|newsletter|\\d+% off|sale|discount|voucher|promo\\w*|offer|deals?|win a|free spins|sponsored|live now|suggested for you|recommended|trending|otp|verification|security code|sign[- ]?in|log[- ]?in|password)\\b", I)

    fun tender(t: String) = TENDER.containsMatchIn(t)
    fun junk(t: String) = JUNK.containsMatchIn(t) || SharedChat.secret(t)

    /** An email worth looking at: subject and sender only, and most of an inbox never leaves the phone. */
    private val PLAN = Regex("\\b(?:book(?:ed|ing)|ticket|reservation|confirm\\w*|itinerary|flight|train|hotel|check[- ]?in|order|deliver\\w*|dispatch\\w*|parcel|interview|application|invit\\w*|appointment|meeting|exam|course|enrol\\w*|register\\w*|event|class|tour|table for|rsvp|deadline|expir\\w*|renew\\w*)\\b", I)
    fun mail(line: String) = PLAN.containsMatchIn(line) && !junk(line) && !tender(line)

    fun banned(about: String, stopped: List<String>) = stopped.any { FollowRules.same(it, about) || (it.length >= 4 && about.contains(it, true)) }

    // ---------------------------------------------------------------- homework

    /** A web search never carries what someone wrote to the user, an address, or a number that could be theirs. */
    fun search(q: String, facts: List<Fact>): String? {
        val t = q.replace(Regex("\\s+"), " ").trim()
        if (t.length !in 4..90 || t.contains('@') || Regex("\\d{5,}").containsMatchIn(t) || SharedChat.secret(t) || tender(t)) return null
        val w = words(t)
        val runs = if (w.size < 4) emptyList() else w.windowed(4).map { it.joinToString(" ") }
        return t.takeIf { facts.none { f -> f.private && words(f.text).joinToString(" ").let { p -> runs.any { it in p } } } }
    }

    private fun words(t: String) = t.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }

    // ---------------------------------------------------------------- what she writes

    private val WORDS = mapOf("one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12)
    private fun numbers(t: String): Set<Int> {
        val out = mutableSetOf<Int>()
        // 7pm, 7:30 pm and 19:30 are the same to a reader
        Regex("(\\d{1,2})(?:[:.](\\d{2}))?\\s?(am|pm)\\b", I).findAll(t).forEach { m ->
            val h = m.groupValues[1].toInt(); out += h; out += if (m.groupValues[3].equals("pm", true) && h < 12) h + 12 else h
        }
        Regex("\\d+").findAll(t.replace(Regex("(?<=\\d),(?=\\d{3})"), "")).forEach { m -> m.value.toIntOrNull()?.let { out += it; if (it in 13..23) out += it - 12 } }
        return out
    }

    /** Numbers in [text] that appear in nothing she was given: made up, so the message may not go out like that. */
    fun invented(text: String, given: String): List<Int> {
        val known = numbers(given) + WORDS.filterKeys { Regex("\\b$it\\b", I).containsMatchIn(given) }.values
        val said = Regex("\\d+").findAll(text.replace(Regex("(?<=\\d),(?=\\d{3})"), "")).mapNotNull { it.value.toIntOrNull() }.toSet()
        return said.filter { it !in known && !(it + 12 in known && Regex("\\b$it(?:[:.]\\d\\d)?\\s?pm", I).containsMatchIn(text)) && it != 0 }
    }

    /** Ready to be sent: short, one voice, nothing secret in it. */
    fun message(t: String): String? = t.replace(Regex("[*_`#]+"), "").replace(Regex("[ \\t]+"), " ").replace(Regex("\\n{3,}"), "\n\n").trim()
        .takeIf { it.length in 12..600 && !SharedChat.secret(it) }

    /** "your calendar, and what you told me on 3 December". Only sources of facts that exist; null when she can't say. */
    fun how(ids: List<String>, facts: List<Fact>): String? {
        val l = ids.mapNotNull { i -> facts.firstOrNull { it.id == i }?.from }.distinct().take(4)
        return when (l.size) { 0 -> null; 1 -> l[0]; else -> l.dropLast(1).joinToString(", ") + " and " + l.last() }
    }

    // ---------------------------------------------------------------- later

    /** Kept only when it lies ahead, and not for long after its moment. */
    fun later(id: Long, about: String?, how: String?, at: String?, until: String?, now: LocalDateTime, kept: List<Later>, stopped: List<String>): Later? {
        val a = FollowRules.clean(about) ?: return null
        val t = time(at) ?: return null
        if (t <= now || t > now.plusDays(200) || how.isNullOrBlank() || banned(a, stopped) || kept.size >= MAX_LATER || kept.any { FollowRules.same(it.about, a) && it.at.toLocalDate() == t.toLocalDate() }) return null
        val end = time(until)?.takeIf { it > t } ?: t.plusHours(20)
        return Later(id, a, how, t, minOf(end, t.plusDays(4)))
    }

    fun time(t: String?): LocalDateTime? {
        val s = t.orEmpty().trim().replace(' ', 'T')
        return runCatching { LocalDateTime.parse(s.take(16)) }.getOrNull() ?: runCatching { LocalDate.parse(s.take(10)).atTime(11, 0) }.getOrNull()
    }

    fun due(kept: List<Later>, now: LocalDateTime) = kept.filter { it.at <= now && now <= it.until }.sortedBy { it.at }
    fun over(kept: List<Later>, now: LocalDateTime) = kept.filter { it.until < now }
}
