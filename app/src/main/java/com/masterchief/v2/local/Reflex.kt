package com.masterchief.v2.local

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Commands Spartan understands by itself, with no AI and no internet. The whole sentence has to be the command:
 * "open Chrome" is one, "open Chrome and find me a hotel" isn't, and goes to the AI as usual.
 *
 * Nothing here can send, delete files, pay, install or approve anything. No Android code, so ReflexTest checks these
 * rules on every build.
 */
internal object Reflex {

    sealed interface Hit
    /** Carry this out. [instant]: so clear that it needn't go to the AI even when there is internet. */
    data class Do(val tool: String, val args: Map<String, String> = emptyMap(), val instant: Boolean = true) : Hit
    /** Read this back first; carry it out only when the user agrees. Used when there's no AI to ask. */
    data class Ask(val tool: String, val args: Map<String, String>, val question: String) : Hit
    /** Understood, but something is missing. Used when there's no AI to ask. */
    data class Hint(val text: String) : Hit

    const val HELP = "Without the internet I can open apps, set reminders, alarms and timers, read your reminders, notifications, " +
        "texts, missed calls and calendar, change the brightness, switch Do Not Disturb, start night or drive mode, and tell you " +
        "the time, battery and storage."

    // ---------------------------------------------------------------- tidying what was said

    private val LEAD = Regex(
        "^(?:(?:hey|hi|ok|okay|so|now|please|alright|right|yes|yeah|well|just|cortana|master chief|chief|spartan) )*" +
            "(?:(?:can|could|will|would) you |i want you to |i need you to |i'?d like you to |go ahead and |help me to |help me )?" +
            "(?:please |kindly |now |just |quickly )*", RegexOption.IGNORE_CASE
    )
    private val TAIL = Regex("(?: (?:please|now|right now|for me|thanks|thank you|cortana|master chief|chief))+$", RegexOption.IGNORE_CASE)

    /** The command itself, without greetings, politeness or punctuation. */
    fun core(said: String): String {
        val t = said.replace('\u2019', '\'')
            .replace(Regex("\\b([ap])\\.? ?m\\b\\.?", RegexOption.IGNORE_CASE), "$1m")
            .replace(Regex("(\\d)([ap]m)\\b", RegexOption.IGNORE_CASE), "$1 $2")
            .replace(Regex("[,!?;\"“”…]|\\.(?!\\d)"), " ")
            .replace(Regex("\\s+"), " ").trim()
        return t.replace(LEAD, "").replace(TAIL, "").trim()
    }

    private fun rx(p: String) = Regex("^(?:$p)$", RegexOption.IGNORE_CASE)
    private fun squash(t: String) = t.lowercase().filter { it.isLetterOrDigit() }

    // ---------------------------------------------------------------- numbers and times

    private val SMALL = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
        "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen")
    private val TENS = listOf("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
    private val NUM = "(?:\\d{1,3}|(?:${TENS.joinToString("|")})(?:[ -](?:${SMALL.subList(1, 10).joinToString("|")}))?|(?:${SMALL.drop(1).reversed().joinToString("|")}))\\b"

    fun number(t: String): Int? {
        t.trim().toIntOrNull()?.let { return it }
        val w = t.trim().lowercase().split(' ', '-').filter { it.isNotEmpty() }
        return when (w.size) {
            1 -> SMALL.indexOf(w[0]).takeIf { it >= 0 } ?: TENS.indexOf(w[0]).takeIf { it >= 0 }?.let { (it + 2) * 10 }
            2 -> TENS.indexOf(w[0]).takeIf { it >= 0 }?.let { a -> SMALL.indexOf(w[1]).takeIf { it in 1..9 }?.let { (a + 2) * 10 + it } }
            else -> null
        }
    }

    private const val WEEKDAY = "monday|tuesday|wednesday|thursday|friday|saturday|sunday"
    private const val DAY = "(?:today|tonight|this (?:morning|afternoon|evening)|tomorrow(?: morning| afternoon| evening| night)?|every ?day|daily|" +
        "every weekday|on weekdays|every (?:$WEEKDAY)|(?:on |this )?(?:$WEEKDAY)(?: morning| afternoon| evening| night)?)"
    private val CLOCK = "(?:half past $NUM|(?:a )?quarter (?:past|to) $NUM|noon|midday|midnight|\\d{1,2}[:.]\\d{2}|$NUM(?: (?:oh )?$NUM)?(?: o'?clock)?)" +
        "(?: [ap]m)?(?: in the (?:morning|afternoon|evening)| at night)?"
    private val ABS = "(?:$DAY )?(?:(?:at|by|for) )?$CLOCK(?: $DAY)?"
    private val REL = "in (?:$NUM|an?|half an) (?:min(?:ute)?s?|hours?|days?)"
    private val WHEN_END = Regex("(?:^| )($REL|$ABS)$", RegexOption.IGNORE_CASE)
    private val WHEN_START = Regex("^($REL|$ABS)(?= (?:to|that|about) )", RegexOption.IGNORE_CASE)
    private val DAY_RX = Regex("(?:^| )($DAY)(?= |$)", RegexOption.IGNORE_CASE)

    /** A moment, how often it comes round, and how it is read back. */
    data class Moment(val at: LocalDateTime, val repeat: String, val spoken: String, val minutes: Int? = null)

    /** Hour and minute as said, and whether that settles morning or afternoon. */
    private data class Clock(val h: Int, val m: Int, val exact: Boolean)

    private fun clock(t: String, period: String): Clock? {
        val s = t.lowercase()
        if (Regex("\\b(?:noon|midday)\\b").containsMatchIn(s)) return Clock(12, 0, true)
        if ("midnight" in s) return Clock(24, 0, true)
        val (h, m) = Regex("half past ($NUM)").find(s)?.let { (number(it.groupValues[1]) ?: return null) to 30 }
            ?: Regex("quarter (past|to) ($NUM)").find(s)?.let { val n = number(it.groupValues[2]) ?: return null; if (it.groupValues[1] == "to") (if (n == 1) 12 else n - 1) to 45 else n to 15 }
            ?: Regex("(\\d{1,2})[:.](\\d{2})").find(s)?.let { it.groupValues[1].toInt() to it.groupValues[2].toInt() }
            ?: Regex("($NUM)(?: (?:oh )?($NUM))?").find(s)?.let { (number(it.groupValues[1]) ?: return null) to (if (it.groupValues[2].isEmpty()) 0 else number(it.groupValues[2]) ?: return null) }
            ?: return null
        if (h > 23 || m > 59) return null
        if (h > 12 || h == 0) return Clock(h, m, true)
        val p = "$s $period"
        return when {
            Regex("\\bam\\b|morning").containsMatchIn(p) -> Clock(h % 12, m, true)
            Regex("\\bpm\\b|afternoon|evening").containsMatchIn(p) -> Clock(h % 12 + 12, m, true)
            Regex("\\bnight|tonight").containsMatchIn(p) -> if (h == 12) Clock(24, m, true) else if (h < 5) Clock(h, m, true) else Clock(h + 12, m, true)
            else -> Clock(h, m, false)
        }
    }

    private val TIME_FMT = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
    private fun say(t: LocalDateTime) = t.format(TIME_FMT).lowercase()
    private fun sayDay(d: LocalDate, now: LocalDate) = when (d) {
        now -> "today"
        now.plusDays(1) -> "tomorrow"
        else -> "on " + d.format(DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.US))
    }

    /** [alarm]: an hour on its own means the morning. Null when it isn't a clear time, or it has gone. */
    fun moment(text: String, now: LocalDateTime, alarm: Boolean = false): Moment? {
        val s = text.trim().lowercase()
        Regex("^in ($NUM|an?|half an) (min|hour|day)").find(s)?.let { r ->
            val unit = when (r.groupValues[2]) { "min" -> 1; "hour" -> 60; else -> 1440 }
            val n = when (r.groupValues[1]) { "a", "an" -> unit; "half an" -> if (unit == 60) 30 else return null; else -> (number(r.groupValues[1]) ?: return null) * unit }
            if (n < 1) return null
            val at = now.plusMinutes(n.toLong())
            return Moment(at, "none", "in ${length(n)}, at ${say(at)}" + if (at.toLocalDate() == now.toLocalDate()) "" else " " + sayDay(at.toLocalDate(), now.toLocalDate()), n)
        }
        val day = DAY_RX.find(s)?.groupValues?.get(1).orEmpty()
        val rest = s.replaceFirst(day, " ").trim()
        // a bare number is only a time when something says so
        if (!Regex("^(?:at|by|for) |\\b[ap]m\\b|\\d[:.]\\d|noon|midday|midnight|o'?clock|half past|quarter|in the |at night").containsMatchIn(rest)) return null
        val c = clock(rest, day) ?: return null
        val today = now.toLocalDate()
        val weekday = DayOfWeek.entries.firstOrNull { it.name.lowercase() in day }
        val repeat = when {
            weekday != null && day.startsWith("every") -> "weekly"
            "weekday" in day -> "weekdays"
            day.startsWith("every") || day == "daily" -> "daily"
            else -> "none"
        }
        fun on(d: LocalDate, h: Int) = if (h == 24) d.plusDays(1).atTime(0, c.m) else d.atTime(h, c.m)
        /** The time on day [d], choosing morning or afternoon when that wasn't said. */
        fun pick(d: LocalDate): LocalDateTime? {
            val both = when {
                c.exact -> listOf(c.h)
                alarm -> listOf(if (c.h in 4..11) c.h else c.h % 12 + 12)
                // for another day or a routine, what's left of today says nothing about which one is meant
                d != today || repeat != "none" -> listOf(if (c.h in 7..11) c.h else c.h % 12 + 12)
                else -> listOf(c.h % 12, c.h % 12 + 12)
            }.map { on(d, it) }.filter { it > now }
            return both.firstOrNull { it.hour in 7..21 } ?: both.firstOrNull()
        }
        fun next(ok: (LocalDate) -> Boolean) = (0L..8L).map { today.plusDays(it) }.filter(ok).firstNotNullOfOrNull { pick(it) }
        val at = when {
            repeat == "weekdays" -> next { it.dayOfWeek <= DayOfWeek.FRIDAY }
            repeat == "daily" -> next { true }
            weekday != null -> next { it.dayOfWeek == weekday }
            day.startsWith("tomorrow") -> pick(today.plusDays(1))
            day.isNotEmpty() -> pick(today)
            else -> next { true }
        } ?: return null
        val spoken = when (repeat) {
            "daily" -> "every day at ${say(at)}"
            "weekdays" -> "every weekday at ${say(at)}"
            "weekly" -> "every ${at.dayOfWeek.name.lowercase().replaceFirstChar { it.uppercase() }} at ${say(at)}"
            else -> "${sayDay(at.toLocalDate(), today)} at ${say(at)}"
        }
        return Moment(at, repeat, spoken)
    }

    private fun length(min: Int): String = when {
        min % 1440 == 0 -> (min / 1440).let { if (it == 1) "1 day" else "$it days" }
        min % 60 == 0 -> (min / 60).let { if (it == 1) "1 hour" else "$it hours" }
        else -> if (min == 1) "1 minute" else "$min minutes"
    }

    private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US)
    private fun Moment.stamp() = if (minutes != null) "in $minutes minutes" else at.format(STAMP)

    // ---------------------------------------------------------------- the commands

    private const val ON = "(?:turn on|switch on|put on|enable|activate|start)"
    private const val OFF = "(?:turn off|switch off|put off|disable|deactivate|stop|end)"
    private const val DND = "(?:the )?(?:do not disturb|don't disturb|dnd)(?: mode)?"
    private val DND_ON = rx("$ON $DND|(?:turn |switch |put )?$DND(?: on)?")
    private val DND_OFF = rx("$OFF $DND|(?:turn |switch |put )?$DND off")
    private const val MODES = "(night|bedtime|sleep|drive|driving|car|normal)"
    private val MODE_ON = rx("(?:(?:$ON|switch to|go to|go into|change to|set|enter) )?(?:the )?$MODES mode(?: on)?")
    private val MODE_OFF = rx("(?:$OFF|leave|exit) (?:the )?$MODES mode|(?:turn |switch )?(?:the )?$MODES mode off")
    private val BRIGHT = rx("(?:(?:set|turn|put|change|make|adjust) )?(?:the |my )?(?:screen )?brightness (?:up |down )?(?:to |at |on )?(?:the )?" +
        "(max|maximum|full|highest|min|minimum|low|lowest|half|auto|automatic|(?:a |one )?hundred|$NUM)(?: ?%| percent)?")
    private val TIME = rx("(?:what(?:'s| is) |tell me |say )?the time(?: is it)?|what time is it|time")
    private val DATE = rx("(?:what(?:'s| is) |tell me )?(?:the date|today's date)(?: today)?|what day is (?:it|today)(?: today)?|what(?:'s| is) today")
    private val BATTERY = rx("(?:(?:what(?:'s| is)|how(?:'s| is)|check|tell me|show me) )?(?:my |the )?(?:phone'?s? )?battery(?: level| percentage| life| status)?|" +
        "how much (?:battery|charge)(?: life)?(?: do i have| have i got| is)?(?: left)?")
    private val STORAGE = rx("how much (?:storage|space|free space|storage space)(?: do i have| have i got| is)?(?: left| free| available)?(?: on my phone)?")
    private val HELP_ASK = rx("what can you do (?:offline|without (?:the )?(?:internet|network|data|wi-?fi|connection))|(?:list |show me )?(?:the |your )?offline commands")

    private const val LOOK = "(?:(?:what(?:'s| is| are| were)|show(?: me)?|list|read(?: me| out)?|check|tell me|do i have|have i got|are there|any) )?(?:any |all )?(?:of )?(?:my |the )?(?:new |latest |last |recent |unread )?"
    private val REMINDERS = rx("${LOOK}reminders(?: do i have| are set)?|what reminders do i have(?: set)?")
    private val NOTES = rx("$LOOK(?:notifications?|messages?|whats ?apps?)(?: do i have)?")
    private val TEXTS = rx("$LOOK(?:texts?|text messages?|sms(?:es)?)(?: do i have)?")
    private val CALLS = rx("$LOOK(?:missed calls?)(?: do i have)?|who called(?: me)?|did (?:anyone|anybody) call(?: me)?")
    private val CALENDAR = rx("$LOOK(?:calendar|schedule|appointments?|events)(?: for| on)?(?: today)?|what(?:'s| is) on (?:my |the )?(?:calendar|schedule)(?: for)?(?: today)?|what(?:'s| is) (?:my )?schedule today")
    private val PRESS = rx("(?:go )?(back)|go (home)|(?:go to|show) (?:the |my )?(home) ?screen")

    private val CANCEL = rx("(?:cancel|delete|remove) (?:the |my )?(?:(.+?) reminder|reminder (?:to |for |about |at )?(.+))")
    private val REMIND = Regex("^(?:remind me|set (?:a |another )?reminder|(?:make|create|add) (?:a |another )?reminder)(?: (.*))?$", RegexOption.IGNORE_CASE)
    private val ALARM = Regex("^(?:set (?:an |the |my |another )?alarm|wake me(?: up)?)(?: (.*))?$", RegexOption.IGNORE_CASE)
    private val TIMER = rx("(?:(?:set|start) )?(?:a |the )?(?:timer (?:for |of )?($NUM|an?|half an) (min(?:ute)?s?|hours?)|($NUM)[ -](min(?:ute)?|hour) timer)")
    private val OPEN = rx("(?:open|open up|launch|start|go to|bring up)(?: the)? (.+?)(?: app| application)?")

    /** [apps]: the names of the apps on the phone, asked for only when needed. */
    fun parse(said: String, now: LocalDateTime, apps: () -> List<String>): Hit? {
        val s = core(said)
        if (s.isEmpty() || s.length > 160) return null
        return when {
            HELP_ASK.matches(s) -> Do("help")
            TIME.matches(s) -> Do("time")
            DATE.matches(s) -> Do("date")
            BATTERY.matches(s) -> Do("battery")
            STORAGE.matches(s) -> Do("storage")
            DND_ON.matches(s) -> Do("do_not_disturb", mapOf("on" to "true"))
            DND_OFF.matches(s) -> Do("do_not_disturb", mapOf("on" to "false"))
            MODE_OFF.matches(s) -> Do("run_routine", mapOf("name" to "normal"))
            MODE_ON.matches(s) -> Do("run_routine", mapOf("name" to when (MODE_ON.matchEntire(s)!!.groupValues[1].lowercase()) {
                "night", "bedtime", "sleep" -> "night"; "normal" -> "normal"; else -> "drive" }))
            BRIGHT.matches(s) -> brightness(BRIGHT.matchEntire(s)!!.groupValues[1].lowercase())
            REMINDERS.matches(s) -> Do("list_reminders", instant = false)
            TEXTS.matches(s) -> Do("get_text_messages", mapOf("limit" to "3"), instant = false)
            NOTES.matches(s) -> Do("get_notifications", mapOf("limit" to "8", "since_hours" to "24"), instant = false)
            CALLS.matches(s) -> Do("get_call_log", mapOf("limit" to "5", "missed_only" to "true"), instant = false)
            CALENDAR.matches(s) -> Do("get_calendar", mapOf("days_ahead" to "1"), instant = false)
            PRESS.matches(s) -> Do("press", mapOf("button" to if (s.contains("back", true)) "back" else "home"), instant = false)
            CANCEL.matches(s) -> CANCEL.matchEntire(s)!!.let { m -> (m.groupValues[1] + m.groupValues[2]).trim() }.let { w ->
                if (Regex("(?:all|every|each|both|any)\\b.*", RegexOption.IGNORE_CASE).matches(w)) Hint("Say which reminder to cancel, for example “cancel the dentist reminder”.")
                else Do("cancel_reminder", mapOf("which" to w), instant = false)
            }
            TIMER.matches(s) -> timer(TIMER.matchEntire(s)!!)
            REMIND.matches(s) -> reminder(REMIND.matchEntire(s)!!.groupValues[1], now)
            ALARM.matches(s) -> alarm(ALARM.matchEntire(s)!!.groupValues[1], now)
            OPEN.matches(s) -> open(OPEN.matchEntire(s)!!.groupValues[1], s, apps())
            else -> null
        }
    }

    private fun brightness(w: String): Hit? {
        val v = when {
            w.startsWith("auto") -> "auto"
            w.startsWith("max") || w == "full" || w == "highest" || w.endsWith("hundred") -> "100"
            w.startsWith("min") || w.startsWith("low") -> "5"
            w == "half" -> "50"
            else -> number(w)?.takeIf { it in 0..100 }?.coerceAtLeast(1)?.toString() ?: return null
        }
        return Do("set_brightness", mapOf("level" to v))
    }

    private fun timer(m: MatchResult): Hit? {
        val n = m.groupValues[1].ifEmpty { m.groupValues[3] }.lowercase()
        val hour = m.groupValues[2].ifEmpty { m.groupValues[4] }.startsWith("h", true)
        val min = when (n) { "a", "an" -> 1; "half an" -> return if (hour) timerFor(30) else null; else -> number(n) ?: return null } * (if (hour) 60 else 1)
        return if (min in 1..1440) timerFor(min) else null
    }

    private fun timerFor(min: Int) = Ask("set_reminder", mapOf("text" to "Your ${length(min)} timer is up", "when" to "in $min minutes", "repeat" to "none"),
        "Timer for ${length(min)}. Shall I start it?")

    private fun reminder(rest: String, now: LocalDateTime): Hit {
        val r = rest.trim()
        val found = WHEN_START.find(r)?.let { it.groupValues[1] to r.substring(it.range.last + 1) }
            ?: WHEN_END.find(r)?.let { it.groupValues[1] to r.substring(0, it.range.first) }
        val what = (found?.second ?: r).trim().replace(Regex("^(?:to|that|about|for) ", RegexOption.IGNORE_CASE), "").trim()
        val m = found?.let { moment(it.first, now) }
        return when {
            what.isEmpty() || Regex("to|that|about|for", RegexOption.IGNORE_CASE).matches(what) -> Hint("Tell me what and when, for example “remind me to call the bank tomorrow at 9 am”.")
            m == null -> Hint("I need a clear time that's still to come, for example “remind me to $what tomorrow at 9 am”.")
            else -> Ask("set_reminder", mapOf("text" to what.replaceFirstChar { it.uppercase() }, "when" to m.stamp(), "repeat" to m.repeat),
                "Remind you: “$what”, ${m.spoken}. Shall I save it?")
        }
    }

    private fun alarm(rest: String, now: LocalDateTime): Hit {
        val m = WHEN_END.find(rest.trim())?.takeIf { it.range.first == 0 }?.let { moment(it.groupValues[1], now, alarm = true) }
        return when {
            m == null -> Hint("I need a clear time, for example “set an alarm for 6:30 am”.")
            // the Clock app only takes a time of day, so it would ring at the next one
            m.repeat != "none" || m.at >= now.plusDays(1) -> Hint("Without the internet I can only set an alarm for the next 24 hours. For later, ask me for a reminder.")
            else -> Ask("set_alarm", mapOf("time" to m.at.format(DateTimeFormatter.ofPattern("HH:mm", Locale.US))), "Alarm ${m.spoken}. Shall I set it?")
        }
    }

    private fun open(name: String, s: String, apps: List<String>): Hit? {
        val asked = listOf(name, name.replace(Regex("^my ", RegexOption.IGNORE_CASE), ""), s.replace(Regex("^\\w+ (?:up |the )?", RegexOption.IGNORE_CASE), "")).map(::squash).filter { it.isNotEmpty() }
        apps.firstOrNull { squash(it) in asked }?.let { return Do("open_app", mapOf("name" to it)) }
        // "chrome" for "Google Chrome": only without the AI, and only when just one app fits
        val w = asked.getOrNull(1) ?: return null
        val near = apps.filter { a -> w.length >= 3 && a.split(Regex("[^\\p{L}\\p{N}]+")).any { squash(it) == w } }
        if (near.size == 1) return Do("open_app", mapOf("name" to near[0]), instant = false)
        return if (s.startsWith("open", true) || s.startsWith("launch", true)) Hint(
            if (near.size > 1) "Which one: ${near.take(4).joinToString(" or ")}?" else "I heard “$s”, but I can't find an app called $name."
        ) else null
    }

    // ---------------------------------------------------------------- answers

    private const val POLITE = "(?: (?:please|thanks|thank you|cortana|master chief|chief|yes|now|go ahead|do it|save it|set it|start it))*"
    private val YES = rx("(?:(?:ok|okay|yes|yeah|yep|sure|please|cortana|chief) )*(?:yes|yeah|yep|ok|okay|sure|correct|go ahead|do it|save it|set it|start it|that's (?:right|fine|correct)|sounds good)$POLITE")
    private val NO = rx("(?:(?:ok|okay|no|nope|cortana|chief|actually) )*(?:no|nope|cancel(?: it| that)?|never ?mind|forget (?:it|that)|leave (?:it|that)|don't(?: (?:save|set|start|do) it)?|not now|stop)(?: (?:please|thanks|thank you|cortana|chief|now))*")

    fun yesNo(said: String): Boolean? = said.replace('\u2019', '\'').replace(Regex("[^\\p{L}\\p{N}']+"), " ").trim().let {
        if (YES.matches(it)) true else if (NO.matches(it)) false else null
    }

    private val WRONG = Regex(
        "^(?:(?:no|nope|hey|cortana|chief|sorry|oh|wait) )*(?:that's (?:wrong|not (?:it|right|what i (?:said|asked(?: for)?|meant|wanted)))|" +
            "(?:the )?wrong (?:app|one)|not that(?: one| app)?|i (?:didn't|did not) (?:ask|say|mean)\\b.*|undo that|you got (?:it|that) wrong)\\b.*",
        RegexOption.IGNORE_CASE
    )
    /** "That's wrong", "not that one": the last command was misunderstood. A plain "no" isn't enough. */
    fun saysWrong(said: String) = WRONG.matches(said.replace('\u2019', '\'').replace(Regex("[^\\p{L}\\p{N}']+"), " ").trim())

    private val FAILED = Regex("^(?:NO ACCESS|NOTHING|COULDN'T|Couldn't|Could not|Unknown|That time|Give the|No installed|Missing|⚠)")
    fun failed(result: String) = FAILED.containsMatchIn(result.trimStart())

    /** A tool's result, written for the AI, in words for the user. */
    fun plain(tool: String, result: String): String {
        val r = result.trim()
        if (r.startsWith("NO ACCESS")) return r.removePrefix("NO ACCESS").trimStart(':', ' ').replaceFirstChar { it.uppercase() }
        val ids = Regex("#\\d+ ")
        fun lines(empty: String, intro: String, f: (String, String) -> String?): String {
            val l = r.lines().mapNotNull { x -> Regex("^\\[(.+?)] (.*)$").find(x)?.let { f(it.groupValues[1], it.groupValues[2]) } }
            return if (l.isEmpty()) empty else "$intro\n" + l.joinToString("\n")
        }
        return when (tool) {
            "get_notifications" -> lines("No new notifications.", "Your latest notifications:") { t, x ->
                if (x.contains(" (dismissed)")) null else x.replace(Regex(" \\{ref [^}]*}$"), "") + " ($t)"
            }
            "get_text_messages" -> lines("No text messages.", "Your latest texts:") { t, x -> "${x.removePrefix("from ").replaceFirstChar { it.uppercase() }} ($t)" }
            "get_call_log" -> lines("No missed calls.", "Missed calls:") { t, x -> "${x.removePrefix("MISSED ")} ($t)" }
            "get_calendar" -> if (r.startsWith("No events")) "Nothing in your calendar for today." else "In your calendar:\n$r"
            "list_reminders" -> if (r.startsWith("No reminders")) r else "Your reminders:\n" + r.replace(ids, "")
            "cancel_reminder" -> when {
                r.startsWith("Cancelled") -> "Cancelled: " + r.substringAfter(": ").replace(ids, "")
                r.contains("several different") -> "More than one reminder fits, so I haven't cancelled any. Say it with its time:\n" + r.substringAfter('\n').replace(ids, "")
                r.startsWith("NOTHING") -> "I couldn't find that reminder, so nothing was cancelled."
                else -> r.replace(ids, "")
            }
            else -> r.substringBefore("\n\n").replace(ids, "").replace("NO ACCESS: ", "")
        }
    }

    /** Words the offline ear should expect. */
    val VOCABULARY: List<String> by lazy {
        (("hey please can you could now the my a an to at for in on off up is it what what's how much do i have any me of and " +
            "open launch start go back home screen set turn switch put enable disable stop cancel delete remove reminder reminders remind alarm wake timer " +
            "brightness full maximum minimum lowest half automatic hundred percent do not disturb mode night bedtime drive driving normal " +
            "time date day battery level left storage space free read show check list new latest last unread notifications messages texts text missed calls who called " +
            "calendar schedule today tonight tomorrow every monday tuesday wednesday thursday friday saturday sunday morning afternoon evening noon midnight " +
            "minute minutes hour hours quarter past o'clock yes no okay sure save cortana chief").split(' ') + SMALL.drop(1) + TENS).distinct()
    }
}
