package com.masterchief.v2.auto

import java.util.Calendar

/** Finds the reminder the user means. No Android code, so ReminderMatchTest checks it on every build. */
internal object ReminderMatch {

    data class Entry(val id: Long, val text: String, val at: Long, val repeat: String)

    sealed interface Pick {
        data class Hit(val ids: List<Long>) : Pick
        data class Several(val ids: List<Long>) : Pick
        data object None : Pick
    }

    private fun words(t: String) = Regex("[\\p{L}\\p{N}']+").findAll(t.lowercase()).map { it.value }.toList()

    private val URGENT_LEAD = Regex("\\b(?:an? |another )?(?:very |really )?urgent reminder\\b", RegexOption.IGNORE_CASE)
    private val URGENT_TAIL = Regex("[,.;:]? (?:and )?(?:it's|it is|its|this is|that's|this one's|this one is|make it|mark it(?: as)?|set it as)(?: very| really)? urgent[.! ]*$", RegexOption.IGNORE_CASE)

    /** "set an urgent reminder to…", "remind me…, it's urgent": the request without those words, and whether they were there. */
    fun urgency(said: String): Pair<String, Boolean> {
        val s = said.replace('\u2019', '\'')
        val r = s.replace(URGENT_LEAD, "a reminder").replace(URGENT_TAIL, "")
        return if (r == s) said to false else r to true
    }

    /** Identical reminders share a key: same words, same time, same repeat. */
    fun key(e: Entry): String {
        val c = Calendar.getInstance().apply { timeInMillis = e.at }
        val time = if (e.repeat == "daily" || e.repeat == "weekdays") c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE) else (e.at / 60_000).toString()
        return words(e.text).joinToString(" ") + "|" + time + "|" + e.repeat
    }

    private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private const val MONTH = "(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*"
    private val DAYS = listOf("sunday", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday")
    private val STOP = setOf("the", "a", "an", "my", "to", "for", "of", "on", "at", "in", "reminder", "reminders", "one", "ones", "that", "this", "it",
        "about", "cancel", "delete", "remove", "please", "and", "me", "remind", "i", "set", "all", "every", "day", "daily", "weekly", "weekdays",
        "today", "tomorrow", "skill", "alarm", "am", "pm", "every", "everyday", "o'clock", "clock")

    private class Time(val h: Int, val m: Int, val exact: Boolean)

    fun pick(list: List<Entry>, what: String, now: Long = System.currentTimeMillis()): Pick {
        if (list.isEmpty()) return Pick.None
        val raw = what.trim().lowercase().replace('’', '\'')
        if (Regex("^(?:(?:cancel|delete|remove|clear) )?(?:all|everything|every reminder|every one|all of them|all (?:of )?(?:my |the )?reminders)[.! ]*$").matches(raw))
            return Pick.Hit(list.map { it.id })
        fun copies(l: List<Entry>): Pick {
            val keys = l.map { key(it) }.toSet()
            return if (keys.size == 1) Pick.Hit(list.filter { key(it) in keys }.map { it.id }) else Pick.Several(l.map { it.id })
        }
        val num = Regex("#(\\d+)").find(raw)?.groupValues?.get(1) ?: raw.takeIf { Regex("\\d{3,}").matches(it) }
        if (num != null) list.filter { (it.id % 100000).toString() == num || it.id.toString() == num }.takeIf { it.isNotEmpty() }?.let { return copies(it) }
        list.filter { it.text.equals(raw, true) }.takeIf { it.isNotEmpty() }?.let { l -> copies(l).let { if (it is Pick.Hit) return it } }

        // take dates out first, so "2026-12-24 12:00" and "24 Dec 12:00" leave only the time
        var q = raw
        var date: Triple<Int?, Int, Int>? = null
        fun cut(r: String, f: (MatchResult) -> Triple<Int?, Int, Int>) {
            if (date != null) return
            Regex(r).find(q)?.let { m -> date = f(m); q = q.removeRange(m.range) }
        }
        cut("\\b(\\d{4})-(\\d{1,2})-(\\d{1,2})(?:t(?=\\d))?") { m -> Triple(m.groupValues[1].toInt(), m.groupValues[2].toInt() - 1, m.groupValues[3].toInt()) }
        cut("\\b(\\d{1,2})(?:st|nd|rd|th)?(?: of)? $MONTH\\b") { m -> Triple(null, MONTHS.indexOf(m.groupValues[2]), m.groupValues[1].toInt()) }
        cut("\\b$MONTH (\\d{1,2})(?:st|nd|rd|th)?\\b(?!:)") { m -> Triple(null, MONTHS.indexOf(m.groupValues[1]), m.groupValues[2].toInt()) }

        q = q.replace(Regex("\\b(?:12 )?(?:noon|midday)\\b"), "12:00pm").replace(Regex("\\b(?:12 )?midnight\\b"), "12:00am")
            .replace(Regex("\\b(\\d{1,2}) ?o ?'? ?clock\\b"), "$1:00")
        val times = Regex("\\b(\\d{1,2})(?:[:.](\\d{2}))?(?:\\s*([ap])\\.?m\\b)?").findAll(q).mapNotNull { m ->
            val (hs, ms, ap) = m.destructured
            val alone = q.trim() == hs || Regex("\\bat $").containsMatchIn(q.substring(0, m.range.first))
            if (ms.isEmpty() && ap.isEmpty() && !alone) return@mapNotNull null
            var h = hs.toInt()
            if (h > 24) return@mapNotNull null
            if (ap == "p" && h < 12) h += 12
            if (ap == "a" && h == 12) h = 0
            Time(h % 24, ms.toIntOrNull() ?: 0, ap.isNotEmpty() || h > 12)
        }.toList()

        val all = words(raw)
        val said = words(q).filter { it.length > 1 && it !in STOP && it.none(Char::isDigit) && it !in DAYS && it !in DAYS.map { d -> d.take(3) } }
        if (said.isEmpty() && times.isEmpty() && date == null && list.map { key(it) }.toSet().size == 1 && all.none { it in DAYS || it == "today" || it == "tomorrow" })
            return copies(list)                                  // "cancel it", and there's only one

        fun score(e: Entry): Int {
            val c = Calendar.getInstance().apply { timeInMillis = e.at }
            var s = 0
            date?.let { (y, mo, d) ->
                val same = c.get(Calendar.MONTH) == mo && c.get(Calendar.DAY_OF_MONTH) == d && (y == null || c.get(Calendar.YEAR) == y)
                if (same) s += 3 else if (e.repeat == "none") return 0
            }
            val text = words(e.text)
            said.forEach { w -> if (text.any { it.startsWith(w) || (w.length > 4 && it.length > 3 && w.startsWith(it)) }) s += 3 }
            val h = c.get(Calendar.HOUR_OF_DAY); val m = c.get(Calendar.MINUTE)
            s += times.maxOfOrNull { t ->
                when {
                    t.m != m -> 0
                    t.h == h -> 5
                    !t.exact && t.h + 12 == h -> 4               // "3:00" for 15:00
                    else -> 0
                }
            } ?: 0
            val start = Calendar.getInstance().apply { timeInMillis = now; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
            val day = Math.floorDiv(e.at - start, 86_400_000L)
            if ("today" in all && day == 0L) s += 2
            if ("tomorrow" in all && day == 1L) s += 2
            val name = DAYS[c.get(Calendar.DAY_OF_WEEK) - 1]
            if (all.any { it == name || it == name.take(3) }) s += 2
            return s
        }
        val scored = list.map { it to score(it) }.filter { it.second > 0 }
        if (scored.isEmpty()) return Pick.None
        val best = scored.maxOf { it.second }
        val top = scored.filter { it.second == best }.map { it.first }
        // "all my 12:00 reminders"
        if (Regex("^(?:(?:cancel|delete|remove|clear) )?(?:all|both)\\b").containsMatchIn(raw)) return Pick.Hit(top.map { it.id })
        return copies(top)
    }
}
