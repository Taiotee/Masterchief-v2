package com.masterchief.v2.local

/**
 * What Spartan may remember from a command the AI carried out well, so that it can do it alone next time. Only a few
 * harmless actions, and only sentences that mean the same thing every time. Never anything that sends, deletes, pays,
 * installs or approves. No Android code, so LearnRulesTest checks these rules on every build.
 */
internal object LearnRules {

    data class Call(val tool: String, val args: Map<String, String>, val result: String)
    data class Lesson(val phrase: String, val tool: String, val args: Map<String, String>)

    /** The only actions that can ever be learned, with the details they may carry. */
    val ALLOWED: Map<String, Set<String>> = mapOf(
        "open_app" to setOf("name"),
        "run_routine" to setOf("name"),
        "set_brightness" to setOf("level"),
        "do_not_disturb" to setOf("on"),
    )

    /** Looking at the screen changes nothing, so it doesn't make an action a different one. */
    private val LOOKS = setOf("read_screen", "look_at_screen", "wait", "device_status")

    /** Depends on what came before, asks for more than one thing, or says not to. */
    private val DEPENDS = setOf(
        "it", "that", "this", "them", "those", "these", "again", "same", "other", "another", "one", "him", "her", "he", "she", "they", "there", "instead", "too", "also", "back",
        "and", "then", "after", "before", "when", "if", "until", "but", "or", "not", "don't", "dont", "never", "except", "without", "yes", "no",
        "tomorrow", "today", "tonight", "later", "minutes", "hour", "hours", "every",
    )
    /** Asks for something these actions don't do: opening the app was only the first step. */
    private val MORE = setOf(
        "send", "text", "message", "reply", "tell", "write", "post", "pay", "transfer", "buy", "order", "sell", "delete", "remove", "clear", "uninstall", "install", "approve", "call", "ring", "dial",
        "chat", "conversation", "page", "site", "website", "link", "file", "document", "photo", "picture", "video", "song", "playlist", "email", "mail",
        "search", "find", "look", "read", "show", "check", "play", "download", "save", "share", "with", "from", "in", "inside", "for", "about", "password", "pin", "code",
    )

    fun key(said: String) = Reflex.core(said).lowercase().replace(Regex("[^\\p{L}\\p{N}']+"), " ").trim()

    fun allowed(tool: String, args: Map<String, String>) = ALLOWED[tool]?.let { ok -> args.keys.all { it in ok } && args.isNotEmpty() } == true

    /** The lesson in one finished request, or null when there isn't a safe one. */
    fun lesson(said: String, calls: List<Call>): Lesson? {
        val did = calls.filter { it.tool !in LOOKS }.distinctBy { it.tool to it.args }
        val one = did.singleOrNull() ?: return null
        if (!allowed(one.tool, one.args) || Reflex.failed(one.result) || one.result.contains("NO ACCESS") || one.result.contains("⚠")) return null
        if (one.tool == "open_app" && !one.result.startsWith("Opened")) return null
        val phrase = key(said)
        val words = phrase.split(' ')
        if (words.size !in 2..8 || phrase.length > 60 || words.any { it in DEPENDS || it.endsWith("'s") && it != "it's" }) return null
        if (one.tool == "open_app" && (words.any { it in MORE } || words.first() !in setOf("open", "launch", "start", "go", "bring"))) return null
        if (one.tool != "open_app" && words.any { it in MORE - setOf("for", "in", "about") }) return null
        if (Regex("\\d").containsMatchIn(phrase) && one.args.values.none { v -> Regex("\\d+").findAll(phrase).all { it.value in v } }) return null
        return Lesson(phrase, one.tool, one.args)
    }

    /** Seen once: good enough when there's no internet. Seen working twice: done at once. */
    fun usable(times: Int, noAi: Boolean) = times >= if (noAi) 1 else 2

    /** How often it has worked after working once more. Doing something else with the same words starts again. */
    fun next(times: Int, same: Boolean) = if (same) (times + 1).coerceAtMost(99) else 1

    /** The user said it was wrong: it has to prove itself again before it is used. */
    const val AFTER_WRONG = -1
}
