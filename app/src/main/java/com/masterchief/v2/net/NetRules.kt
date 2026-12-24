package com.masterchief.v2.net

/**
 * How good the internet is, in words the user can act on, and what live conversation does about a bad one.
 * No Android code, so NetRulesTest checks it on every build.
 */
internal object NetRules {

    enum class Level(val label: String) {
        UNKNOWN("NOT CHECKED"), GOOD("GOOD"), SLOW("SLOW"), WEAK("WEAK"), NONE("NO INTERNET")
    }

    /** What live conversation sends all the time at full quality, in kbps (lighter sound is half of it). */
    const val LIVE_KBPS = 350

    /** [delay]: ms until Google answers, null if it didn't. [lost]: how many of [tries] got no answer. Speeds in kbps, null if not measured. */
    fun level(online: Boolean, delay: Int?, lost: Int, tries: Int, up: Int? = null, down: Int? = null): Level = when {
        !online -> Level.NONE
        delay == null -> if (tries == 0) Level.UNKNOWN else Level.NONE
        lost * 2 >= tries && lost > 0 -> Level.WEAK
        delay > 1500 || (up != null && up < LIVE_KBPS) || (down != null && down < 250) -> Level.WEAK
        lost > 0 || delay > 500 || (up != null && up < LIVE_KBPS * 2) || (down != null && down < 800) -> Level.SLOW
        else -> Level.GOOD
    }

    fun speed(kbps: Int): String = if (kbps >= 1000) "%.1f Mbps".format(java.util.Locale.US, kbps / 1000.0) else "$kbps kbps"

    /** What it means for Spartan. */
    fun meaning(l: Level): String = when (l) {
        Level.UNKNOWN -> "I haven't checked it yet."
        Level.GOOD -> "Good enough for everything, live conversation included. If something is slow now, it isn't your internet."
        Level.SLOW -> "Fine for typing and orders. Live conversation may answer late."
        Level.WEAK -> "Too weak for a smooth live conversation; typing should still get through, slowly. It's the connection, not Spartan."
        Level.NONE -> "Nothing is getting through, so anything that needs the internet has to wait. It's the connection, not Spartan."
    }

    /** One sentence for beside an error, or "" when the internet isn't to blame. */
    fun blame(l: Level): String = when (l) {
        Level.WEAK -> "Your internet is very weak right now, so this is the connection, not Spartan."
        Level.NONE -> "Your phone has no working internet right now, so this is the connection, not Spartan."
        Level.SLOW -> "Your internet is slow right now, which may be why."
        else -> ""
    }

    private val ASKS = Regex(
        "^(?:(?:hey|ok|okay|please|cortana|master chief|chief|can you|could you|so) )*" +
            "(?:(?:check|test|run|do|show(?: me)?|tell me)(?: (?:on|about))?(?: (?:my|the|a|our))? (?:internet|network|connection|wi ?fi|signal)(?: (?:speed|connection|signal|quality|status|strength))?(?: (?:test|check))?|" +
            "(?:speed|internet|network|connection) (?:test|check)|" +
            "(?:how(?: s| is)|is) (?:my|the|our) (?:internet|network|connection|wi ?fi|signal)(?: (?:speed|connection|signal|quality|status|strength))?(?: (?:okay|ok|good|bad|slow|weak|fine|working|down))?|" +
            "what(?: s| is) (?:my|our) (?:internet|network|connection|wi ?fi|signal) (?:speed|quality|status|strength|like))" +
            "(?: (?:please|now|right now|today|cortana|master chief|chief|for me))*$"
    )

    /** "Check my internet": Spartan answers this itself, because the AI can't be reached when it matters. */
    fun asks(said: String): Boolean = ASKS.matches(said.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim())

    // ---------------------------------------------------------------- live conversation on a bad connection

    /** Each piece of sound is this long. */
    private const val PIECE_MS = 50
    /** This much sound waiting to go out means the connection isn't keeping up. */
    const val BEHIND = 700 / PIECE_MS
    private const val FULL = 3000 / PIECE_MS

    /**
     * Should this piece of sound go out? [waiting]: pieces still queued. On a good connection nothing waits and
     * everything goes. When it falls behind, half of the silence is left out so it can catch up; far behind, everything
     * is, because words that arrive too late are worse than words asked for again.
     */
    fun send(waiting: Int, loud: Boolean, n: Long): Boolean = when {
        waiting < BEHIND -> true
        waiting < FULL -> loud || n % 2 == 0L
        else -> false
    }

    /** Lighter sound (half the data, like a phone call) only when the connection is really bad; full quality otherwise. */
    fun light(l: Level, ageMs: Long): Boolean = l == Level.WEAK && ageMs < 2 * 60_000L

    /** How long to wait in silence. After the user has spoken, a poor connection gets longer to bring the answer. */
    fun patience(usual: Long, owedAnswer: Boolean, l: Level): Long =
        if (owedAnswer && l != Level.GOOD && l != Level.UNKNOWN) maxOf(usual, 20_000L) else usual

    /** Is this failure the connection's fault, rather than Gemini's? */
    fun isNetwork(e: String) = Regex(
        "resolve host|UnknownHost|No address|unreachable|timed? ?out|failed to connect|Connection reset|Software caused|ECONN|ENET|" +
            "didn't receive pong|connection abort|broken pipe|unexpected end of stream|stream was reset|socket (?:is )?closed|internet", RegexOption.IGNORE_CASE
    ).containsMatchIn(e)

    /** Halves 16 kHz sound to 8 kHz, smoothing first so it doesn't hiss. [last]: the final sample of the piece before. */
    fun halve(pcm: ShortArray, n: Int, last: Short): ShortArray = ShortArray(n / 2) { i ->
        val a = if (i == 0) last.toInt() else pcm[2 * i - 1].toInt()
        val c = if (2 * i + 1 < n) pcm[2 * i + 1].toInt() else pcm[2 * i].toInt()
        ((a + 2 * pcm[2 * i] + c) / 4).toShort()
    }
}
