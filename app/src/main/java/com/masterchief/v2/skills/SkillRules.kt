package com.masterchief.v2.skills

import java.util.Calendar

/** The rules for approving and scheduling skills. No Android code, so SkillRulesTest checks them on every build. */
internal object SkillRules {

    // ---------------------------------------------------------------- spoken approval

    data class Item(val id: Long, val name: String, val trigger: String, val approved: Boolean)

    sealed interface Decision {
        /** Not about approving a skill: carry on as normal. */
        data object None : Decision
        data class Approve(val id: Long) : Decision
        /** The user hasn't just heard what this skill does: read it out before accepting an approval. */
        data class ReadFirst(val id: Long) : Decision
        data class AlreadyOn(val id: Long) : Decision
        /** Sounded like agreement, but not clear enough. */
        data class Unclear(val id: Long) : Decision
    }

    private const val LEAD = "^(?:(?:hey|hi|ok|okay|yes|yeah|yep|sure|right|alright|please|and|so|go ahead and|cortana|master chief|chief) )*"
    private val APPROVE = Regex(LEAD + "(?:i (?:do |now |hereby |fully )?)?(?:approved?|activate|authori[sz]ed?)(?: of)?(?: (.*))?$")
    private val YES = Regex(LEAD + "(?:yes|yeah|yep|ok|okay|sure|do it|go ahead|confirm|confirmed|i confirm|i agree|agreed|sounds good|that s fine|turn it on|switch it on|save it)(?: please| now)*$")
    private val PRONOUN = setOf("", "it", "this", "that", "skill", "this skill", "that skill", "the skill", "this one", "that one")

    fun norm(t: String) = t.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    /**
     * What the user's own words mean for the skills. Only a plain, complete approval counts: an approving word plus
     * the skill's name, or "it" right after the skill was read out. Anything added ("…but change the time") or a mere
     * "yes" never switches a skill on.
     *
     * [readId]: the skill read out to the user recently. [readLast]: that was the last thing Spartan said.
     * [lastSaid]: Spartan's last message, so its own voice coming back through the microphone isn't taken for the user.
     */
    fun decide(said: String, skills: List<Item>, readId: Long?, readLast: Boolean, lastSaid: String): Decision {
        val t = norm(said)
        val read = skills.firstOrNull { it.id == readId && !it.approved }
        val m = APPROVE.find(t)
        if (m == null) return if (read != null && readLast && YES.matches(t)) Decision.Unclear(read.id) else Decision.None
        val target = m.groupValues[1].replace(Regex("(?: (?:please|now|thanks|thank you|for me|cortana|chief))+$"), "").trim()
            .let { if (it in setOf("please", "now")) "" else it }
        val bare = target.replace(Regex("^(?:(?:the|my|skill|new|called|named) )+"), "").replace(Regex(" skill$"), "")
        fun key(s: String) = norm(s).replace(" ", "")
        val hit = when {
            target in PRONOUN -> read?.takeIf { readLast } ?: return Decision.None
            else -> skills.filter { s -> listOf(target, bare).any { it.isNotBlank() && (key(it) == key(s.name) || key(it) == key(s.trigger)) } }
                .let { l -> l.singleOrNull() ?: l.singleOrNull { key(it.name) == key(bare) } }
                ?: return if (read != null && readLast && target.split(' ').size <= 4) Decision.Unclear(read.id) else Decision.None
        }
        if (hit.approved) return Decision.AlreadyOn(hit.id)
        if (said.trim().endsWith("?")) return Decision.Unclear(hit.id)
        if ((" " + norm(lastSaid) + " ").contains(" $t ")) return Decision.Unclear(hit.id)
        return if (hit.id == read?.id) Decision.Approve(hit.id) else Decision.ReadFirst(hit.id)
    }

    /** Sounds like someone approving something (used when only the live voice's rewording is available). */
    fun soundsLikeApproval(t: String) = APPROVE.containsMatchIn(norm(t))

    /** Read out by Spartan itself, from the saved skill, so the user approves what will really run. Avoids the approving phrases. */
    fun readBack(name: String, trigger: String, steps: List<String>, whenText: String?): String =
        "New skill: “$name”. " + (if (whenText != null) "It runs by itself $whenText. " else "It runs when you say “$trigger”. ") +
            "It will: " + steps.mapIndexed { i, s -> "${i + 1}, ${s.trim().trimEnd('.')}" }.joinToString("; ") + ". " +
            "It's off for now. To switch it on, tell me you approve."

    // ---------------------------------------------------------------- when it runs

    private val DAYS = listOf("sun", "mon", "tue", "wed", "thu", "fri", "sat")

    fun dayMatches(days: String?, dayOfWeek: Int): Boolean {
        val d = days?.trim()?.lowercase().orEmpty().replace(Regex("\\s*(?:-|–|\\bto\\b)\\s*"), "-")
        if (d.isBlank() || d == "daily" || d == "every day" || d == "everyday") return true
        val today = dayOfWeek - 1
        fun index(p: String) = DAYS.indexOfFirst { p.trim().startsWith(it) }
        return d.split(',', ' ').filter { it.isNotBlank() }.any { part ->
            when {
                part.startsWith("weekday") -> today in 1..5
                part.startsWith("weekend") -> today == 0 || today == 6
                '-' in part -> {
                    val a = index(part.substringBefore('-')); val b = index(part.substringAfter('-'))
                    a >= 0 && b >= 0 && (if (a <= b) today in a..b else today >= a || today <= b)
                }
                else -> index(part) == today
            }
        }
    }

    /** The next time after [from] this should run, or null if it never will. [date] = yyyy-MM-dd for a one-time job. */
    fun nextRun(time: String, days: String?, date: String?, from: Long): Long? {
        val (h, m) = Regex("^(\\d{1,2}):(\\d{2})$").find(time.trim())?.destructured?.let { (a, b) -> a.toInt() to b.toInt() } ?: return null
        if (h > 23 || m > 59) return null
        val c = Calendar.getInstance().apply {
            timeInMillis = from
            set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        if (!date.isNullOrBlank()) {
            val (y, mo, d) = Regex("^(\\d{4})-(\\d{1,2})-(\\d{1,2})$").find(date.trim())?.destructured ?: return null
            c.set(y.toInt(), mo.toInt() - 1, d.toInt())
            return c.timeInMillis.takeIf { it > from }
        }
        repeat(8) {
            if (c.timeInMillis > from && dayMatches(days, c.get(Calendar.DAY_OF_WEEK))) return c.timeInMillis
            c.add(Calendar.DAY_OF_YEAR, 1)
        }
        return null
    }

    /** Working another app by hand. */
    private val HANDS = Regex("\\b(?:open|launch|go to|tap|click|press|type (?:in|out|the|a|my)|scroll|swipe|log ?in|sign in|clear (?:\\S+ ){0,3}cache)\\b", RegexOption.IGNORE_CASE)
    private val SCREEN = Regex("\\b(?:whatsapp|telegram|instagram|facebook|chrome|browser|app|send|message|post|share|upload|book|order|buy|pay|play)\\b", RegexOption.IGNORE_CASE)
    /** What Spartan looks up or sets by itself, without another app on the screen. */
    private val BACKGROUND = Regex("\\b(?:weather|forecast|news|headlines|briefing|calendar|appointments?|reminders?|missed calls?|text messages|texts|sms|emails?|inbox|battery|" +
        "phone health|screen time|step count|spending|budget|transactions|subscriptions|crypto|bitcoin|solana|portfolio|do not disturb|brightness|(?:night|drive|normal) mode|" +
        "internet (?:speed|connection)|search the (?:web|internet)|web search)\\b", RegexOption.IGNORE_CASE)
    /** Telling the user something: Spartan does that itself, in a notification and the chat. */
    private val TELLS_ME = Regex("^(?:(?:and|then|finally|after that|afterwards),? )*(?:report|summari[sz]e|tell me|notify me|let me know|give me|show me|send me|message me|remind me)\\b", RegexOption.IGNORE_CASE)
    /** Looking through the phone's files and space, which needs no app: "check the size of WhatsApp videos". */
    private val STORAGE = Regex("\\b(?:storage|(?:free |disk )?space|duplicates?|junk|(?:large|largest|big|biggest|old|unused|temporary) (?:\\S+ )?(?:files?|videos?|photos?|downloads?|folders?|media)|thumbnails?|apks?)\\b", RegexOption.IGNORE_CASE)

    /** The first step that has to work the screen (so the phone must be unlocked), or null when none does. */
    fun screenStep(chief: Boolean, steps: List<String>): String? = steps.firstOrNull { raw ->
        val s = raw.trim()
        when {
            HANDS.containsMatchIn(s) -> true
            // notifications are read as they arrive, whichever app they come from
            TELLS_ME.containsMatchIn(s) || STORAGE.containsMatchIn(s) || Regex("\\bnotifications?\\b", RegexOption.IGNORE_CASE).containsMatchIn(s) -> false
            SCREEN.containsMatchIn(s) -> true
            BACKGROUND.containsMatchIn(s) -> false
            // Master Chief's jobs are mostly done in other apps: one that isn't clearly otherwise waits for the unlock
            else -> chief
        }
    }

    enum class Outcome { DONE, WAITING, FAILED, UNKNOWN }

    /** What the job's report says. Without a clear DONE it is never shown as done. */
    fun outcome(report: String): Outcome {
        val w = Regex("[A-Za-z]+").find(report.trimStart('*', '#', ' ', '\n', '✓'))?.value?.uppercase()
        return when {
            report.trimStart().startsWith("⚠") -> Outcome.FAILED
            w == "DONE" -> Outcome.DONE
            w == "WAITING" -> Outcome.WAITING
            w == "FAILED" -> Outcome.FAILED
            else -> Outcome.UNKNOWN
        }
    }
}
