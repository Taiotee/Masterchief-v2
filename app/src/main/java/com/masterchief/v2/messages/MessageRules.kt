package com.masterchief.v2.messages

/**
 * The rules for sending anything in the user's name: it is read out in full, and goes only when the user's own words
 * clearly say so. No Android code, so MessageRulesTest checks them on every build.
 */
internal object MessageRules {

    enum class Decision {
        /** Not an answer to the read-out: carry on as normal (a change to the message goes to the AI). */
        NONE,
        SEND, CANCEL,
        /** Read it (again) first. */
        READ,
        /** Sounded like agreement, but not clear enough. */
        UNCLEAR,
    }

    fun norm(t: String) = t.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    private const val LEAD = "^(?:(?:hey|ok|okay|yes|yeah|yep|sure|right|alright|please|and|so|well|cortana|master chief|chief) )*"
    private const val THING = "(?:it|that|this|them|(?:the|that|this|my) (?:message|text|email|e mail|mail|reply|sms|one))"
    private const val TAIL = "(?: (?:now|please|then|thanks|thank you|yes|cortana|master chief|chief|go ahead|and send(?: $THING)?|send(?: $THING)?|i approve|approved?|$THING|as it is|like that))*$"

    private val SEND = Regex("$LEAD(?:you can |you may |i |just )?(?:do |now )?(?:send|approve|approved|confirm|confirmed|go ahead|do it)$TAIL")
    /** Said when it isn't clear what "it" is, these still mean a message. */
    private val ABOUT_SENDING = Regex("\\b(?:send|message|text|email|reply|sms)\\b")
    private val YES = Regex(
        "^(?:(?:ok|okay|cortana|master chief|chief|oh|and) )*(?:yes|yeah|yep|correct|perfect|that s (?:right|fine|good|okay|ok|perfect)|(?:looks|sounds) good)" +
            "(?: (?:yes|yeah|please|thanks|thank you|now|cortana|master chief|chief|correct|perfect|that s (?:right|fine|good|okay|ok|perfect)|it is|it s (?:okay|ok|fine|good)))*$"
    )
    private val MAYBE = Regex("^(?:(?:ok|okay|sure|alright|right|fine|mm|mhm|uh huh|cool)(?: |$))+(?:cortana|master chief|chief)?$")
    private val CANCEL = Regex(
        "^(?:(?:ok|okay|hey|please|actually|wait|no|nope|cortana|master chief|chief|oh|well) )*" +
            "(?:no|nope|don t|do not|don t send(?: $THING)?|do not send(?: $THING)?|cancel(?: $THING)?|stop|never ?mind|leave(?: $THING)?|discard(?: $THING)?|" +
            "delete(?: $THING)?|forget(?: $THING)?|not now)(?: (?:please|thanks|thank you|now|no|cortana|master chief|chief|at all|anymore|don t send(?: $THING)?|cancel(?: $THING)?|leave(?: $THING)?|never ?mind))*$"
    )
    private val READ = Regex(
        LEAD + "(?:can you |could you )?(?:read|say|repeat)(?: $THING)?(?: (?:again|back|out|to me|out loud|once more|please))*$|${LEAD}(?:what does it say|what was (?:it|that|the message)|come again)(?: again| please)*$"
    )
    private val TO = Regex(" to ([\\p{L}\\p{N}][\\p{L}\\p{N} ]*?)(?= (?:now|please|then|thanks|thank you|cortana|chief)\\b|$)")

    /**
     * What the user's own words mean for the message that's waiting. [who]: the person it's for.
     * [readLast]: the read-out was the last thing Spartan said. [sensitive]: a plain "yes" isn't enough.
     */
    fun decide(said: String, who: String, readLast: Boolean, sensitive: Boolean): Decision {
        var t = norm(said)
        if (t.isEmpty()) return Decision.NONE
        // "send it to Ada" is an approval only if it is for Ada
        TO.find(t)?.let { m ->
            val names = m.groupValues[1].split(' ')
            if (names.first() == "me") return@let                                   // "read it to me"
            val known = norm(who).split(' ').toSet() + setOf("him", "her", "them")
            if (!known.containsAll(names)) return Decision.NONE
            t = t.removeRange(m.range).trim()
        }
        val question = said.trim().endsWith("?")
        return when {
            READ.matches(t) -> if (readLast) Decision.READ else Decision.NONE
            CANCEL.matches(t) -> if (readLast || Regex("\\b(?:send|cancel) (?:it|the|that|this)\\b").containsMatchIn(t)) Decision.CANCEL else Decision.NONE
            SEND.matches(t) -> when {
                !readLast -> if (ABOUT_SENDING.containsMatchIn(t)) Decision.READ else Decision.NONE
                question -> Decision.UNCLEAR
                else -> Decision.SEND
            }
            !readLast -> Decision.NONE
            YES.matches(t) -> if (sensitive || question) Decision.UNCLEAR else Decision.SEND
            MAYBE.matches(t) -> Decision.UNCLEAR
            else -> Decision.NONE
        }
    }

    /** The same message, letter for letter (only the spacing may differ). */
    fun same(a: String, b: String): Boolean {
        fun flat(t: String) = t.replace(Regex("\\s+"), " ").trim()
        return flat(a) == flat(b)
    }

    // ---------------------------------------------------------------- sensitive content

    private val money = Regex(
        "(₦|\\$|£|€|\\bngn\\b|\\busd\\b|\\bgbp\\b|\\beur\\b)\\s?\\d|\\d[\\d,.]*\\s?(k|m)?\\s?(naira|ngn|usd|dollars?|pounds?|euros?|bucks|btc|eth|sol|usdt|usdc)\\b|" +
            "\\b(bank|account number|acct|transfer|send me money|wire|payment|invoice|refund|loan|crypto|wallet address)\\b",
        RegexOption.IGNORE_CASE
    )
    private val longNumber = Regex("\\b\\d{8,}\\b|(\\d[ -]?){13,19}")
    private val secrets = Regex(
        "\\b(password|passcode|pin|otp|one[- ]time|verification code|security code|cvv|bvn|nin|ssn|social security|passport|" +
            "seed phrase|recovery phrase|private key|login details)\\b",
        RegexOption.IGNORE_CASE
    )

    /** Why this message needs an extra-clear approval, or null. */
    fun sensitive(text: String): String? = when {
        secrets.containsMatchIn(text) -> "it mentions passwords, codes or ID details"
        longNumber.containsMatchIn(text) -> "it contains an account, card or phone number"
        money.containsMatchIn(text) -> "it's about money"
        else -> null
    }

    // ---------------------------------------------------------------- what Spartan says

    /** Read out word for word before anything is sent. Never contains a phrase that would approve it. */
    fun readOut(kind: String, who: String, text: String, why: String?, more: Int): String =
        "$kind to $who: “${text.trim()}”. " +
            (if (why != null) "Careful, $why, so I need to hear the word send or approve. " else "") +
            (if (more > 0) "After this there ${if (more == 1) "is one more" else "are $more more"}. " else "") + "Shall it go?"

    fun askAgain(sensitive: Boolean): String =
        "It hasn't gone yet. " + (if (sensitive) "For this one I need to hear the word send or approve" else "I need a clear yes from you") +
            ", or tell me what to change. Shall it go?"

    /** The AI's own words next to a read-out: dropped when they only repeat the message or talk about approving it. */
    fun besides(reply: String, bodies: List<String>): String {
        val r = norm(reply)
        val chatter = r.split(' ').size <= 40 && Regex("\\b(?:draft(?:ed)?|approv\\w*|confirm\\w*|waiting|ready|send|sent|go ahead|read (?:it|this|that|them)|message|text)\\b").containsMatchIn(r)
        return if (chatter || bodies.any { b -> norm(b).take(40).let { it.length > 3 && it in r } }) "" else reply.trim()
    }
}
