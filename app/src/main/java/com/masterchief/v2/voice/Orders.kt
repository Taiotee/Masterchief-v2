package com.masterchief.v2.voice

/**
 * Live conversation: which spoken words are an order for the phone, and whether Gemini dealt with them properly.
 *
 * Gemini Live only does the talking. Orders go to the user's own model (AI Core), the same way as a typed message.
 * Gemini is asked to pass them on, but it sometimes refuses, forgets, or just says "done"; [missed] spots that, and
 * Spartan then passes the order on itself. Plain text rules, checked by OrdersTest on every build.
 */
internal object Orders {

    private const val LEAD =
        "^(?:(?:hey|hi|ok|okay|so|now|and|then|also|please|alright|right|yes|yeah|no|well|just|abeg|cortana|master chief|chief)[,.! ]+)*" +
            "(?:(?:can|could|will|would) you |i want you to |i need you to |i'?d like you to |i said |go ahead and |help me to |help me )?" +
            "(?:please |kindly |now |just |quickly )*(?:i (?=approve|activate|authori[sz]e))?"

    /** Things only the phone can do. */
    private val ORDER = Regex(
        LEAD + "(?:open|launch|tap|click|press|type|scroll|swipe|send|text|whatsapp|reply|respond to|forward|dial|" +
            "message (?!is\\b|was\\b)|call (?!me\\b|it\\b|yourself\\b)|ring |tell (?!me\\b|us\\b|a\\b|another\\b)|go to|go back|go home|navigate|" +
            "turn (?:on|off|up|down|it|the|my)|switch (?:on|off|to|it|the|my)|put (?:on|off|the|my|it)|enable|disable|" +
            "set (?:a|an|the|my|up|it|alarm|reminder|brightness|volume)|remind me|wake me|schedule|cancel|delete|clear|remove|" +
            "mute|unmute|silence|play (?!a game\\b|along\\b)|pause|skip|take a (?:screenshot|photo|picture|selfie|note)|" +
            "post|download|install|uninstall|restart|reboot|power off|shut ?down|lock|" +
            "start (?:a |an |the |my )?(?:timer|recording|alarm|stopwatch|music|app|call|video)|" +
            "search|google|look (?:up|for)|close|increase|decrease|reduce|lower|raise|dim|copy|paste|share|save|" +
            "remember (?:that|this|my|to)|forget (?:that|my)|" +
            "(?:check|read|show|find|get|pull up|look at)(?: me| out)? (?:my|the|this|all|any|what'?s on)|" +
            "approved?|activate|authori[sz]e|pull up|order|buy|pay|transfer|book)\\b",
        RegexOption.IGNORE_CASE
    )

    /** Questions only the phone can answer: an answer without looking would be made up. */
    private val ABOUT_PHONE = Regex(
        "\\b(?:my|any|new|unread|latest|last)\\s+(?:new |unread |latest |last |recent )?" +
            "(?:notifications?|messages?|emails?|mails?|texts?|calendar|appointments?|reminders?|alarms?|missed calls?|" +
            "battery|storage|spending|transactions?|budget|portfolio|whatsapps?)\\b",
        RegexOption.IGNORE_CASE
    )

    /** "Do it", "go ahead", "try again": carry out what was just asked. */
    private val GO_AHEAD = Regex(
        LEAD + "(?:do (?:it|that|this)(?: now| again| for me| please)*|go ahead|try (?:it |that )?again|carry on|continue|proceed|" +
            "carry (?:it|that) out|execute(?: it| that)?|finish (?:it|that))[.! ]*$",
        RegexOption.IGNORE_CASE
    )

    /** Calls off the job that's running. */
    private val STOP = Regex(
        LEAD + "(?:stop|cancel|abort|never ?mind|leave|forget|stand down)(?: (?:it|that|this|them|all|everything|all of (?:it|them|that|those)|(?:the|this|that|these|those|all|all the|your|my|every) (?:jobs?|tasks?|missions?|orders?)|doing (?:it|that|this)))?" +
            "(?: now| please)*[.! ]*$",
        RegexOption.IGNORE_CASE
    )

    /** Says it has acted, or is about to. */
    private val CLAIM = Regex(
        "\\b(?:i'?ve|i have|i just|i'?ll|i will|i'?m|i am)\\s+(?:just |now |already )?(?:opened|tapped|sent|typed|scrolled|launched|" +
            "switched|messaged|texted|replied|deleted|cleared|enabled|disabled|muted|turned (?:on|off)|open|send|launch|tap|" +
            "opening|sending|launching|turning (?:on|off)|tapping|typing)\\b|^\\s*(?:done|all done|opening|opened|sending|sent|launching)\\b",
        RegexOption.IGNORE_CASE
    )

    private val REFUSAL = Regex(
        "\\b(?:i can'?t|i cannot|i can not|i'?m not able|i am not able|i'?m unable|i am unable|unable to|i won'?t|not able to|not allowed to|" +
            "i don'?t have (?:the |any )?(?:ability|access|tools?|permission|way)|as an ai)\\b",
        RegexOption.IGNORE_CASE
    )

    private fun clean(t: String) = t.replace('\u2019', '\'').trim()

    private fun list(t: String) = Regex("[\\p{L}\\p{N}]+").findAll(clean(t).lowercase()).map { it.value }.filter { it !in FILLERS }.toList()
    private val FILLERS = setOf("um", "uh", "er", "erm", "hmm", "please", "hey", "ok", "okay", "cortana", "chief")

    /**
     * What was really asked. The live voice listens to the sound itself; the caption is written separately, more roughly, and is where most
     * misheard words come from. So the order is what the live voice heard ([understood]), unless it's only a summary of a longer [caption].
     * Not for approvals: those need the user's own words.
     */
    fun best(caption: String, understood: String): String {
        val c = caption.trim(); val u = understood.trim()
        if (u.isEmpty() || c.isEmpty()) return u.ifEmpty { c }
        if (Regex("\\b(?:the user|user wants|user asks)\\b", RegexOption.IGNORE_CASE).containsMatchIn(u)) return c
        return if (list(u).size * 2 < list(c).size) c else u
    }

    /** Both hearings agree, so the words are certain. */
    fun agree(a: String, b: String) = list(a).isNotEmpty() && list(a) == list(b)

    /** The other hearing of the same words, for the model that does the job. [order] is the one it was given; "" when they agree. */
    fun otherHearing(caption: String, understood: String, order: String): String = when {
        caption.isBlank() || understood.isBlank() || agree(caption, understood) -> ""
        order == understood.trim() -> "A rough automatic caption of the same words reads: \"${caption.trim().take(600).replace('\n', ' ')}\". It is often wrong; use it only for a detail the message leaves out, such as the wording of a text they dictated."
        else -> "The live voice understood it as: \"${understood.trim().take(600).replace('\n', ' ')}\". It hears names and words better than the message, which is an automatic caption."
    }

    fun isOrder(said: String) = clean(said).let { ORDER.containsMatchIn(it) || GO_AHEAD.matches(it) }

    fun isStop(said: String) = STOP.matches(clean(said))

    fun asksBack(reply: String) = clean(reply).trimEnd('"', '\'', ' ').endsWith("?")

    /** [late] adds nothing to [order]: nearly all its words are already in it (a late or partial transcript of it). */
    fun same(late: String, order: String): Boolean {
        fun words(t: String) = Regex("[\\p{L}\\p{N}]+").findAll(t.lowercase()).map { it.value }.toSet()
        val x = words(late)
        return x.isNotEmpty() && x.intersect(words(order)).size >= 0.7 * x.size
    }

    /**
     * [u] is only the late transcript of [order], not something new. [spoken]: the order was already in the user's own words, so a
     * word that isn't in it makes [u] something else, such as the same request with the right name.
     */
    fun late(u: String, order: String, spoken: Boolean): Boolean {
        if (com.masterchief.v2.conversation.Corrections.marked(u)) return false
        if (!spoken) return same(u, order)
        fun words(t: String) = Regex("[\\p{L}\\p{N}]+").findAll(t.lowercase()).map { it.value }.toSet()
        return words(u).let { it.isNotEmpty() && words(order).containsAll(it) }
    }

    /** A live answer that shouldn't influence the model doing the job: "I can't do that", or a "done" that wasn't. */
    fun isEmptyTalk(reply: String) = clean(reply).let { REFUSAL.containsMatchIn(it) || CLAIM.containsMatchIn(it) }

    /**
     * Gemini answered [said] with [reply] and passed nothing on. True if it should have.
     * [answering]: the user was answering a question about an order ("Which Ada?", "Shall I save it?").
     */
    fun missed(said: String, reply: String, answering: Boolean): Boolean {
        val s = clean(said)
        if (s.isBlank() || isStop(s)) return false
        if (asksBack(reply)) return false                     // it's finding out more first
        if (answering && s.split(Regex("\\s+")).size <= 25) return true
        return isOrder(s) || ABOUT_PHONE.containsMatchIn(s) || CLAIM.containsMatchIn(clean(reply))
    }
}

/**
 * Is the user talking over her? True from 0.2 s of sound louder than her own echo until 0.8 s after it, one 50 ms piece at a time. Noise that
 * simply goes on, like a TV, stops counting after 3 s, until there has been a moment of quiet.
 */
internal class TalkOver {
    private var loud = 0; private var rest = 0; private var on = 0
    fun feed(heard: Boolean): Boolean {
        if (heard) { loud++; rest = 0 } else { rest++; if (rest > 2) loud = 0; if (rest >= 16) on = 0 }
        if (on > 0) on++ else if (loud >= 4) on = 1
        return on in 1..60
    }
    fun reset() { loud = 0; rest = 0; on = 0 }
}
