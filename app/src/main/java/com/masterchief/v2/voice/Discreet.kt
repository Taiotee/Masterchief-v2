package com.masterchief.v2.voice

/**
 * On a silent phone, with others perhaps in earshot: which answers stay on the screen, and when somebody is ringing again. No Android code, so
 * DiscreetTest checks it on every build.
 */
internal object Discreet {
    private val I = RegexOption.IGNORE_CASE
    /** They want to hear it, private or not. */
    private val ALOUD = Regex("\\b(?:aloud|out loud|read (?:it|them|that|this|those|these)\\b.{0,12}\\bout|read out|say (?:it|that)|tell me anyway|read (?:it|them|that) (?:to me|anyway))\\b", I)
    private val BRIEFING = Regex("\\bbrief(?:ing)?s?\\b|\\bnews\\b|\\bheadlines\\b", I)
    private val CODE = Regex("\\b(?:codes?|otp|pin|passcode|password|passphrase)\\b[^.\\n]{0,40}?(?<![\\w£$€])(?=[\\w-]*\\d)[\\w-]{4,}", I)
    private val MONEY = Regex("\\b(?:balances?|accounts?|overdraft|overdrawn|salary|wages|payslip|transactions?|you(?:'ve| have)? (?:spent|paid|received)|bank statement|debit(?:ed)?|credited)\\b", I)
    private val AMOUNT = Regex("[£$€]\\s?\\d|\\b\\d[\\d,.]*\\s?(?:pounds|dollars|euros|quid|naira|gbp|usd)\\b", I)
    private val MESSAGES = Regex("\\b(?:messages?|texts?|whats ?apps?|e-?mails?|inbox|notifications?)\\b|\\bwhat (?:did|does|has) .{1,30}\\b(?:say|said|write|written|want|send|sent)\\b", I)
    private val SENDING = Regex("^\\W*(?:(?:please|can you|could you|cortana|chief|hey|ok|okay)\\W+)*(?:send|reply|text|message|email|write|tell|whatsapp|draft|clear|delete|mute)\\b", I)
    private val NOTHING = Regex("\\b(?:no|nothing|any) (?:new |unread |recent )?(?:messages?|texts?|e-?mails?|notifications?|new)\\b|\\bnothing new\\b", I)

    /** Better read than heard: codes and passwords, the state of their account, what others wrote to them. */
    fun hide(asked: String, answer: String): Boolean {
        if (ALOUD.containsMatchIn(asked)) return false
        if (CODE.containsMatchIn(answer)) return true
        if (BRIEFING.containsMatchIn(asked)) return false
        if (MONEY.containsMatchIn(answer) && AMOUNT.containsMatchIn(answer)) return true
        return MESSAGES.containsMatchIn(asked) && !SENDING.containsMatchIn(asked) && answer.length > 40 && !(answer.length < 120 && NOTHING.containsMatchIn(answer))
    }

    const val INSTEAD = "That's private, so I've put it in our chat. Say “read it out” if you want to hear it."

    private val TIMER = Regex("\\btimer\\b", I)
    /** A reminder that is really a timer: it's needed at that very moment. */
    fun isTimer(text: String) = TIMER.containsMatchIn(text)

    /** Has the same person rung twice within ten minutes, without being answered? */
    class Rings {
        private class Call(var seen: Long, var over: Boolean = false)
        private val calls = HashMap<String, Call>()
        private val nobody = Regex("^\\s*$|unknown|private|withheld|no caller|hidden", I)

        /** The phone shows [who] ringing; a call may show itself several times. True: a second call. */
        @Synchronized fun ring(who: String, now: Long): Boolean {
            if (nobody.containsMatchIn(who)) return false
            val old = calls[who]
            if (old != null && now - old.seen < (if (old.over) 4_000L else 45_000L)) { old.seen = now; old.over = false; return false }
            calls[who] = Call(now)
            if (calls.size > 30) calls.entries.removeAll { now - it.value.seen > 600_000L }
            return old != null && now - old.seen <= 600_000L
        }
        @Synchronized fun over(who: String, now: Long) { calls[who]?.let { it.seen = now; it.over = true } }
        /** They've spoken, or the user rang them. */
        @Synchronized fun answered(who: String) { calls.remove(who) }
    }
}
