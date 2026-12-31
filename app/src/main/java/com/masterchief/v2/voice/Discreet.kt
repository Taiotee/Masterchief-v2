package com.masterchief.v2.voice

/**
 * Answers the user would rather read than hear, and somebody ringing again. No Android code, so DiscreetTest checks it on every build.
 */
internal object Discreet {
    private val I = RegexOption.IGNORE_CASE
    private val SHOW = Regex(
        "\\b(?:just|only) show (?:me|it)\\b|\\b(?:just|only|put it|show it|show me) (?:in|on) (?:the|our|my) (?:chat|screen)\\b|" +
            "\\b(?:don.?t|do not|without) (?:say(?:ing)?|read(?:ing)?|speak(?:ing)?) (?:it|that|them|this|the answer) (?:out|aloud)\\b", I)

    /** "What's my balance? Just show me": the answer goes in the chat and isn't read out. Only the user decides that; it's never guessed. */
    fun justShow(asked: String) = SHOW.containsMatchIn(asked)

    const val SHOWN = "It's in our chat."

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
