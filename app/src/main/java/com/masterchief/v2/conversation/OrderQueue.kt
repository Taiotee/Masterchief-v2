package com.masterchief.v2.conversation

/**
 * The rules for orders waiting their turn. An order is something the user wants now: if it can't start soon it is
 * dropped and the user is asked, never run later by itself. No Android code, so OrderQueueTest checks it on every build.
 */
internal object OrderQueue {
    /** An order waiting longer than this isn't run, unless the job in front of it was simply working. */
    const val START_MS = 45_000L
    /** …and never after this, whatever the reason for the wait. */
    const val MOST_MS = 180_000L
    /** How long the user can still say "yes" to orders that weren't done. */
    const val KEEP_MS = 30 * 60_000L

    /** May an order that has waited [ageMs] still run? [trouble]: the connection failed while it was waiting. */
    fun stillWanted(ageMs: Long, trouble: Boolean): Boolean = ageMs <= START_MS || (!trouble && ageMs <= MOST_MS)

    private val FILLER = setOf(
        "please", "kindly", "now", "just", "ok", "okay", "hey", "hi", "so", "and", "then", "the", "a", "an", "cortana", "master", "chief",
        "can", "could", "will", "would", "you", "for", "me", "i", "said", "want", "to", "go", "ahead",
    )
    /** Saying these twice means doing them twice. */
    private val AGAIN = Regex("\\b(?:again|more|next|back|scroll|swipe|up|down|another|skip|louder|quieter|brighter|dimmer)\\b", RegexOption.IGNORE_CASE)

    private fun words(t: String) = Regex("[\\p{L}\\p{N}]+").findAll(t.lowercase()).map { it.value }.filterNot { it in FILLER }.toList()

    /** [new] is the same order as [waiting], said again because nothing seemed to happen. */
    fun repeats(waiting: String, new: String): Boolean {
        if (AGAIN.containsMatchIn(new)) return false
        val w = words(new)
        return w.isNotEmpty() && w == words(waiting)
    }

    private fun list(orders: List<String>) = orders.joinToString("; ") { "“${it.trim().trimEnd('.').take(120)}”" }

    /** Told to the user when orders weren't done. Ends in a question only when it makes sense to answer it now. */
    fun report(orders: List<String>, offline: Boolean): String {
        val one = orders.size == 1
        val what = if (one) "I haven't done this: ${list(orders)}." else "I haven't done these ${orders.size} things: ${list(orders)}."
        return if (offline) "There's no internet connection, so $what I won't start ${if (one) "it" else "them"} by myself; I'll ask you when the connection is back."
        else "I couldn't get going in time, so $what ${question(orders.size)}"
    }

    /** Asked once the connection is back. */
    fun backOnline(orders: List<String>): String =
        "I'm connected again. ${if (orders.size == 1) "This wasn't done" else "These ${orders.size} things weren't done"}: ${list(orders)}. ${question(orders.size)}"

    fun question(n: Int) = if (n == 1) "Do you still want it?" else "Do you still want them?"

    private const val LEAD = "^(?:(?:ok|okay|hey|cortana|master chief|chief|please|well|oh) )*"
    private val YES = Regex(
        LEAD + "(?:yes|yeah|yep|sure|go ahead|do (?:it|them|that|those|both|all)|i do|run (?:it|them)|carry on|continue)" +
            "(?: (?:yes|please|now|go ahead|i do|do (?:it|them|that|those|both|all)(?: of them)?|thanks|thank you|cortana|chief))*$"
    )
    private val NO = Regex(
        LEAD + "(?:no|nope|not now|not any ?more|never ?mind|forget (?:it|them|that|about it|about them)|leave (?:it|them|that)|drop (?:it|them|that)|" +
            "cancel(?: (?:it|them|that|all|everything))?|don t(?: do (?:it|them|that))?|do not(?: do (?:it|them|that))?|stop)" +
            "(?: (?:no|please|thanks|thank you|now|i don t|not now|never ?mind|forget (?:it|them)|leave (?:it|them)|cortana|chief))*$"
    )

    private fun norm(t: String) = t.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    /** The user's answer to "Do you still want them?": true, false, or null when it's about something else. */
    fun answer(said: String): Boolean? = norm(said).let { if (YES.matches(it)) true else if (NO.matches(it)) false else null }

    /** One request that does the dropped orders after all. */
    fun redo(orders: List<String>): String =
        if (orders.size == 1) orders[0] else "Do these now, in this order: " + orders.mapIndexed { i, o -> "${i + 1}. ${o.trim().trimEnd('.')}" }.joinToString("; ") + "."
}
