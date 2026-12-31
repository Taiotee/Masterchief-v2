package com.masterchief.v2.auto

/** What each buzz means, so the user knows what's coming in without looking. No Android code, so BuzzesTest checks it on every build. */
internal object Buzzes {
    /** Pause, buzz, pause, buzz… in milliseconds. */
    enum class Beat(val label: String, vararg val ms: Long) {
        THREE_LONG("Three long", 0, 700, 250, 700, 250, 700),
        LONG_SHORT_LONG("Long, short, long", 0, 600, 200, 150, 200, 600),
        LONG_SHORT("Long, short", 0, 600, 200, 150),
        TWO_LONG("Two long", 0, 600, 250, 600),
        THREE_QUICK("Three quick", 0, 130, 130, 130, 130, 130),
        TWO_QUICK("Two quick", 0, 130, 130, 130),
        FOUR_QUICK("Four quick", 0, 130, 130, 130, 130, 130, 130, 130),
        ONE("One", 0, 400),
        OFF("Off"),
    }

    enum class Kind(val label: String, val about: String, val usual: Beat) {
        URGENT("Urgent", "Urgent reminders, timers, and the same person ringing twice", Beat.THREE_LONG),
        PARKING("Parking running out", "", Beat.LONG_SHORT_LONG),
        MISSED("Missed call", "", Beat.LONG_SHORT),
        MONEY("Bank and money", "Payments, declined cards, security alerts", Beat.THREE_QUICK),
        MESSAGE("Message from a person", "Played twice for your VIPs. A group chat buzzes once, then stays quiet for 5 minutes", Beat.TWO_QUICK),
        REMINDER("Spartan OS has something for you", "Reminders and messages from Cortana that she isn't saying out loud", Beat.TWO_LONG),
    }

    fun parse(v: String?): Beat? = Beat.entries.firstOrNull { it.name == v }

    /** The next pattern for one kind that no other kind uses, so two things never feel the same. */
    fun next(now: Beat, others: Collection<Beat>): Beat {
        val all = Beat.entries
        return (1..all.size).map { all[(now.ordinal + it) % all.size] }.first { it == Beat.OFF || it == now || it !in others }
    }

    /** One notification, as far as this matters. [reply]: it is a chat or text message. */
    data class Note(
        val title: String, val text: String, val reply: Boolean, val sms: Boolean = false, val email: Boolean = false,
        val promo: Boolean = false, val money: Boolean = false, val missedCall: Boolean = false, val blocked: Boolean = false,
    )

    private val I = RegexOption.IGNORE_CASE
    private val MISSED = Regex("^\\W*(?:\\d+ )?missed (?:voice |video |phone )?calls?\\b", I)
    /** A text message from the bank, rather than a friend writing about money. */
    private val BANK = Regex("\\b(?:your (?:\\w+ )?(?:account|card|balance)|card ending|a/c|acct|avail(?:able)? bal(?:ance)?|account (?:ending|no|number))\\b", I)

    /** Null: it doesn't buzz (promotions, emails, everything else). */
    fun kind(n: Note): Kind? = when {
        n.blocked -> null
        n.missedCall || MISSED.containsMatchIn(n.title) || MISSED.containsMatchIn(n.text) -> Kind.MISSED
        n.email -> null
        n.reply && n.sms && n.money && BANK.containsMatchIn(n.text) -> Kind.MONEY
        n.reply -> if (n.sms && n.promo) null else Kind.MESSAGE
        n.money && !n.promo -> Kind.MONEY
        else -> null
    }

    /** Keeps a busy chat from buzzing all the time. */
    class Flow {
        private val seen = HashMap<String, String>()
        private val last = HashMap<String, Long>()

        /** [chat]: where it came from. [what]: this very message; shown again, it isn't news. */
        @Synchronized fun ok(chat: String, what: String, group: Boolean, now: Long): Boolean {
            if (seen.put(chat, what) == what) return false
            if (seen.size > 200) seen.clear()
            val l = last[chat]
            if (l != null && now - l < (if (group) 5 * 60_000L else 15_000L)) return false
            last[chat] = now
            if (last.size > 100) last.entries.removeAll { now - it.value > 10 * 60_000L }
            return true
        }
    }
}
