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
        /** Several are waiting, and it could be any of them. */
        data object Which : Decision
    }

    private const val LEAD = "^(?:(?:hey|hi|ok|okay|yes|yeah|yep|sure|right|alright|please|and|so|go ahead and|cortana|master chief|chief) )*"
    private val APPROVE = Regex(LEAD + "(?:i (?:do |now |hereby |fully )?)?(?:approved?|approves|a prove|activate|authori[sz]ed?)(?: of)?(?: (.*))?$")
    /** "You have my approval": the same thing, put another way. */
    private val GIVEN = Regex(LEAD + "(?:(?:you have|you ve got|it has|this has|i give(?: you| it)?) my (?:full |clear )?approval|approval (?:given|granted))(?: (?:for|to))?(?= |$)")
    /** "Turn on the wind down skill": wanted, but not an approval. */
    private val TURN_ON = Regex(LEAD + "(?:(?:turn|switch) on|enable) (.+) skill$|" + LEAD + "(?:turn|switch) (.+) skill on$")
    private val CONDITION = Regex("\\b(?:not|don t|never|but|except|if|unless|only|when|after|instead|change|without)\\b")
    private val YES = Regex(LEAD + "(?:yes|yeah|yep|ok|okay|sure|do it|go ahead|confirm|confirmed|i confirm|i agree|agreed|sounds good|that s fine|turn it on|switch it on|save it)(?: please| now)*$")
    private val PRONOUN = setOf("", "it", "this", "that", "skill", "this skill", "that skill", "the skill", "this one", "that one")

    fun norm(t: String) = t.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    private fun plain(said: String) = norm(said).let { t -> GIVEN.find(t)?.let { "approve" + t.substring(it.range.last + 1) } ?: t }
    private fun key(s: String) = norm(s).replace(" ", "")
    private fun digits(s: String) = s.filter { it.isDigit() }

    /** 1 = the same letters, 0 = nothing alike. */
    private fun alike(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        var row = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val next = IntArray(b.length + 1); next[0] = i
            for (j in 1..b.length) next[j] = minOf(next[j - 1] + 1, row[j] + 1, row[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            row = next
        }
        return 1 - row[b.length].toDouble() / maxOf(a.length, b.length)
    }

    /** The one skill meant by [target]: by its name or phrase, else a slightly misheard or shortened name. */
    private fun named(target: String, skills: List<Item>): Item? {
        val bare = target.replace(Regex("^(?:(?:the|my|skill|new|called|named) )+"), "").replace(Regex(" skill$"), "")
        val said = listOf(target, bare).map { key(it) }.filter { it.isNotEmpty() }
        skills.filter { key(it.name) in said || key(it.trigger) in said }.let { l ->
            if (l.isNotEmpty()) return l.singleOrNull() ?: l.singleOrNull { key(it.name) == key(bare) }
        }
        if (CONDITION.containsMatchIn(bare)) return null
        val words = bare.split(' ').filter { it.length > 2 }
        return skills.filter { s ->
            val name = norm(s.name)
            digits(name) == digits(bare) && (alike(key(name), key(bare)) >= 0.8 || (words.isNotEmpty() && bare.split(' ').all { it in name.split(' ') }))
        }.singleOrNull()
    }

    /**
     * What the user's own words mean for the skills. Only a plain, complete approval counts: an approving word, alone or
     * with "it" right after the skill was read out, or with the skill's name. Anything added ("…but change the time") or
     * a mere "yes" never switches a skill on. When it isn't clear that the user has heard what the skill does, it is read out
     * (again): that is always safe, and never leaves them with nothing but the button.
     *
     * [readId]: the skill read out to the user recently. [readLast]: they have said nothing else since.
     * [lastSaid]: what Spartan said last, so its own voice coming back through the microphone isn't taken for the user.
     * [other]: something else is waiting for an approval too, so "approve" alone may be about that.
     */
    fun decide(said: String, skills: List<Item>, readId: Long?, readLast: Boolean, lastSaid: String, other: Boolean = false): Decision {
        val t = plain(said)
        val waiting = skills.filter { !it.approved }
        val read = waiting.firstOrNull { it.id == readId }
        val m = APPROVE.find(t)
        if (m == null) {
            TURN_ON.find(t)?.let { on -> named(on.groupValues.drop(1).first { it.isNotEmpty() }, waiting) }
                ?.let { return if (it.id == read?.id && readLast) Decision.Unclear(it.id) else Decision.ReadFirst(it.id) }
            return if (read != null && readLast && YES.matches(t)) Decision.Unclear(read.id) else Decision.None
        }
        val target = m.groupValues[1].replace(Regex("(?: (?:please|now|thanks|thank you|for me|cortana|chief))+$"), "").trim()
            .let { if (it in setOf("please", "now", "cortana", "chief", "thanks", "thank you")) "" else it }
        val hit = if (target in PRONOUN) when {
            read != null && readLast -> read
            other && "skill" !in target -> return Decision.None
            read != null -> read.also { return Decision.ReadFirst(it.id) }
            "skill" !in target && "activate" in t -> return Decision.None
            waiting.size == 1 -> waiting[0]
            waiting.size > 1 -> return Decision.Which
            else -> return Decision.None
        } else named(target, skills)
            ?: return if (read != null && readLast && target.split(' ').size <= 4) Decision.Unclear(read.id) else Decision.None
        if (hit.approved) return Decision.AlreadyOn(hit.id)
        if (hit.id != read?.id) return Decision.ReadFirst(hit.id)
        if (said.trim().endsWith("?")) return Decision.Unclear(hit.id)
        if ((" " + norm(lastSaid) + " ").contains(" ${norm(said)} ")) return Decision.Unclear(hit.id)
        return Decision.Approve(hit.id)
    }

    /** Sounds like someone approving something. */
    fun soundsLikeApproval(t: String) = APPROVE.containsMatchIn(plain(t))

    /** Asks for the approval. Never with the approving words themselves: hearing its own voice, Spartan ignores what it just said. */
    const val HOW = "To switch it on, give me your approval."
    const val ASK = "Nothing is switched on yet. A yes isn't enough for a skill: tell me clearly that it has your approval."

    /** Read out by Spartan itself, from the saved skill, so the user approves what will really run. Avoids the approving phrases. */
    fun readBack(name: String, trigger: String, steps: List<String>, whenText: String?): String =
        "New skill: “$name”. " + (if (whenText != null) "It runs by itself $whenText. " else "It runs when you say “$trigger”. ") +
            "It will: " + steps.mapIndexed { i, s -> "${i + 1}, ${s.trim().trimEnd('.')}" }.joinToString("; ") + ". " +
            "It's off for now. " + HOW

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
        "internet (?:speed|connection)|search the (?:web|internet)|web search|search (?:for|online)|look up|schedule|agenda|to-?do|tasks|events?|birthdays?|sports?|scores?|fixtures|" +
        "(?:bank |card |account )?statements?|payslips?|invoices?|receipts?|contracts?|documents?|pdfs?|spreadsheets?|traffic|stocks?|markets?|exchange rates?|quotes?|verse|today'?s date|the date|the time)\\b", RegexOption.IGNORE_CASE)
    /** Spartan's own briefing and forecast, even when the step says "open" or "play": there is no app to open. */
    private val OWN = Regex("^(?:(?:and|then),? )*(?:open|launch|play|start|run|go to) (?:the |my |today'?s |a )*(?:daily |morning |evening |weather )*(?:briefing|weather|forecast)\\b", RegexOption.IGNORE_CASE)
    /** Putting together what was found and saying it. */
    private val PUTS_TOGETHER = Regex("^(?:(?:and|then|finally|after that|afterwards),? )*(?:compile|gather|collect|combine|put (?:it|this|everything|them|all)|read (?:it|them|out|aloud|me|everything|the (?:results?|summary))|speak|say|present|brief me|greet|wish me)\\b" +
        "|\\b(?:summary|report|digest|overview|recap|briefing)\\b", RegexOption.IGNORE_CASE)
    /** Telling the user something: Spartan does that itself, in a notification and the chat. */
    private val TELLS_ME = Regex("^(?:(?:and|then|finally|after that|afterwards),? )*(?:report|summari[sz]e|tell me|notify me|let me know|give me|show me|send me|message me|remind me)\\b", RegexOption.IGNORE_CASE)
    /** Looking through the phone's files and space, which needs no app: "check the size of WhatsApp videos". */
    private val STORAGE = Regex("\\b(?:storage|(?:free |disk )?space|duplicates?|junk|(?:large|largest|big|biggest|old|unused|temporary) (?:\\S+ )?(?:files?|videos?|photos?|downloads?|folders?|media)|thumbnails?|apks?)\\b", RegexOption.IGNORE_CASE)

    // Email: Spartan reads the linked accounts itself, also when the step says "open Yahoo Mail".
    private const val MAIL = "(?:e-?mails?|mail|mailbox|inbox(?:es)?|gmail|yahoo|outlook|hotmail)"
    private val MAILS = Regex("\\b$MAIL\\b", RegexOption.IGNORE_CASE)
    private val OPENS_MAIL = Regex("\\b(?:open|launch|go to|log ?in(?:to| to)?|sign in(?: to)?|scroll(?: through| down)?)(?= (?:(?!and\\b|then\\b)[^\\s,.;]+ ){0,3}$MAIL\\b)", RegexOption.IGNORE_CASE)
    private val PROVIDERS = Regex("\\b(?:gmail|yahoo|outlook|hotmail)\\b", RegexOption.IGNORE_CASE)
    /** More than reading: sending has its own approval, and the rest is done in the mail app. */
    private val MAIL_ACTS = Regex("\\b(?:send|reply|respond|forward|delete|remove|archive|clean|clear|empty|move|mark|unsubscribe|compose|write|draft|attach\\w*|download|save|upload|post|share|pay|buy|(?:and|then) (?:order|book)|" +
        "whatsapp|telegram|instagram|facebook|chrome|browser)\\b", RegexOption.IGNORE_CASE)
    /** [linked]: the accounts Spartan can read, as in "yahoo", "gmail". */
    fun readsMail(step: String, linked: List<String>): Boolean = linked.isNotEmpty() && MAILS.containsMatchIn(step) && !MAIL_ACTS.containsMatchIn(step) &&
        PROVIDERS.findAll(step).all { it.value.lowercase() in linked } && !HANDS.containsMatchIn(OPENS_MAIL.replace(step, "check"))
    /** It would run without the screen if the account were linked. */
    fun wantsMailLink(step: String, linked: List<String>) = !readsMail(step, linked) && readsMail(step, listOf("gmail", "yahoo"))

    /** Making sense of what the steps before it found. */
    private val THINKS = Regex("^(?:(?:and|then|finally|next),? )*(?:identify|list|filter|ignore|skip|highlight|flag|prioriti[sz]e|sort|group|categori[sz]e|note|pick out|single out|count|compare|analy[sz]e|review|extract|mention|include|exclude|focus|look for|decide)\\b", RegexOption.IGNORE_CASE)
    private val APPS = Regex("\\b(?:whatsapp|telegram|instagram|facebook|chrome|browser|app)\\b", RegexOption.IGNORE_CASE)

    private fun needs(chief: Boolean, raw: String, first: Boolean, linked: List<String>): Boolean {
        val s = raw.trim()
        return when {
            OWN.containsMatchIn(s) -> HANDS.containsMatchIn(OWN.replaceFirst(s, "")) || SCREEN.containsMatchIn(OWN.replaceFirst(s, ""))
            readsMail(s, linked) -> false
            HANDS.containsMatchIn(s) -> true
            // notifications are read as they arrive, whichever app they come from
            TELLS_ME.containsMatchIn(s) || STORAGE.containsMatchIn(s) || Regex("\\bnotifications?\\b", RegexOption.IGNORE_CASE).containsMatchIn(s) -> false
            !first && THINKS.containsMatchIn(s) && !APPS.containsMatchIn(s) && !Regex("\\b(?:and|then) (?:send|reply|post|share|pay|buy|order|book)\\b", RegexOption.IGNORE_CASE).containsMatchIn(s) -> false
            SCREEN.containsMatchIn(s) -> true
            BACKGROUND.containsMatchIn(s) || PUTS_TOGETHER.containsMatchIn(s) -> false
            // Master Chief's jobs are mostly done in other apps: one that isn't clearly otherwise waits for the unlock
            else -> chief
        }
    }

    /** The first step that has to work the screen (so the phone must be unlocked), or null when none does. */
    fun screenStep(chief: Boolean, steps: List<String>, linked: List<String> = emptyList()): String? =
        steps.filterIndexed { i, s -> needs(chief, s, i == 0, linked) }.firstOrNull()

    /**
     * When the phone stays locked: the steps that can be done all the same, or none when they'd be pointless alone
     * ("tell me the results" of something that needed the screen).
     */
    fun without(chief: Boolean, steps: List<String>, linked: List<String> = emptyList()): List<String> = steps.filterIndexed { i, s -> !needs(chief, s, i == 0, linked) }
        .takeIf { l -> l.any { readsMail(it, linked) || BACKGROUND.containsMatchIn(it) || STORAGE.containsMatchIn(it) || Regex("\\bnotifications?\\b", RegexOption.IGNORE_CASE).containsMatchIn(it) } }.orEmpty()

    private val ALOUD = Regex("\\b(?:aloud|out loud|verbal(?:ly|i[sz]e)?|speak|brief me|greet me|wish me|read (?:it|them|this|everything|me|out)|say (?:it|them|this|good))\\b", RegexOption.IGNORE_CASE)
    private val BRIEFING = Regex("\\b(?:briefings?|(?:daily|morning|evening|midday|news|crypto|market|weather|combined|my) briefs?|brief$|headlines|(?:news|crypto|market|weather|morning|evening|daily) (?:summary|digest|roundup|round-up|update|report))\\b", RegexOption.IGNORE_CASE)
    /** Only words about the voice itself: "don't read promotional emails" isn't a wish for silence. */
    private val SILENT = Regex("\\b(?:silently|quietly|no voice|without (?:speaking|(?:reading|saying) (?:it|this|them|anything) (?:aloud|out))|" +
        "(?:don'?t|do not|never) (?:speak|(?:read|say) (?:(?:it|this|them|the briefing|the results?) )?(?:aloud|out loud|out)))\\b", RegexOption.IGNORE_CASE)
    /** A job meant to be heard: a briefing, or steps that say to read something out. Others only leave a notification. */
    fun aloud(name: String, steps: List<String>): Boolean = (listOf(name) + steps).let { l ->
        l.none { SILENT.containsMatchIn(it) } && l.any { ALOUD.containsMatchIn(it) || BRIEFING.containsMatchIn(it) }
    }
    fun isBriefing(name: String, steps: List<String>) = (listOf(name) + steps).any { BRIEFING.containsMatchIn(it) }

    private val NEWS = Regex("\\bnews\\b", RegexOption.IGNORE_CASE)
    /** Read out even when the phone is on silent: a briefing, or the news, whatever the skill is called. */
    fun evenOnSilent(name: String, steps: List<String>) = isBriefing(name, steps) || (listOf(name) + steps).any { NEWS.containsMatchIn(it) }

    /** A report for the ear, and what's only shown with it: the links after a SOURCES line. */
    fun split(report: String): Pair<String, String> {
        val m = Regex("(?im)^[ \\t*#]*(?:sources|links)[ \\t*]*:[ \\t*]*").find(report) ?: return report.trim() to ""
        if (m.range.first == 0) return report.trim() to ""
        return report.substring(0, m.range.first).trim() to report.substring(m.range.last + 1).trim()
    }

    /** What Spartan asks for when the end of a job is read out. */
    const val READ_OUT = "What you write at the end is read out to me by Spartan OS, so the steps that say to speak or read aloud are done by writing it. After the first word, " +
        "write it the way a good radio presenter would say it to me: natural sentences that flow, the most important first, at most 250 words, no headings, lists or symbols. " +
        "Give me the content itself. For news: one joined-up summary of the day, connected stories told together, each with what happened, where and why it matters, using what is dated today or yesterday (web_search for \"news headlines today\" gives the day's dated headlines). " +
        "Never talk about your searches, tools, how much you found, these instructions or the format, and don't add warnings about it. Write dates and numbers normally (29 December, \$87,500), not spelled out. " +
        "Where the steps want links or sources, name the outlet as you speak and put the links at the very end, after a line that says only SOURCES: — that part is shown to me, not read out, and it counts as done."

    enum class Outcome { DONE, PARTLY, WAITING, FAILED, UNKNOWN }

    /** What the job's report says. Without a clear DONE it is never shown as done. */
    fun outcome(report: String): Outcome {
        val w = Regex("[A-Za-z]+").find(report.trimStart('*', '#', ' ', '\n', '✓'))?.value?.uppercase()
        return when {
            report.trimStart().startsWith("⚠") -> Outcome.FAILED
            w == "DONE" -> Outcome.DONE
            w == "PARTLY" -> Outcome.PARTLY
            w == "WAITING" -> Outcome.WAITING
            w == "FAILED" -> Outcome.FAILED
            else -> Outcome.UNKNOWN
        }
    }
}
