package com.masterchief.v2.local

/**
 * What Spartan does with the command its own small AI picked. It is only a guess at what was meant, so: anything that
 * looks like a refusal, a second order, a message, money or deleting is left alone; what only looks something up is done;
 * opening an app is done; and every change is read back first. It can't reach anything [Reflex] can't.
 * No Android code, so BrainTest checks it on every build.
 */
internal object BrainRules {
    /** Below this it isn't sure enough to count as understood. */
    const val SURE = 0.5f

    /** Never guessed at: "don't…", two things at once, and everything that sends, pays, deletes or needs another tool. */
    private val LEAVE = Regex(
        "\\b(?:don'?t (?!want|let|block|disturb)|do not (?!disturb|want|let|block)|never|and (?!can|i can)|then|send|tell (?!me)|let \\w+ know|call my|delete|erase|get rid|" +
            "uninstall|transfer|buy|pay|book|order|post|install|wi-?fi|bluetooth|remind me|alarm|timer)\\b", RegexOption.IGNORE_CASE)
    private val NAME = Regex("^(?:(?:hey|hi|ok|okay|please|cortana|master chief|chief|spartan)[,. ]+)+", RegexOption.IGNORE_CASE)
    private const val THE_APP = "the app"

    private fun change(tool: String, arg: String, value: String, question: String) = Reflex.Ask(tool, mapOf(arg to value), question)

    private fun hit(command: String): Reflex.Hit? = when (command) {
        "time", "date", "battery", "storage" -> Reflex.Do(command, instant = false)
        "notifications" -> Reflex.Do("get_notifications", mapOf("limit" to "8", "since_hours" to "24"), instant = false)
        "text messages" -> Reflex.Do("get_text_messages", mapOf("limit" to "3"), instant = false)
        "missed calls" -> Reflex.Do("get_call_log", mapOf("limit" to "5", "missed_only" to "true"), instant = false)
        "calendar" -> Reflex.Do("get_calendar", mapOf("days_ahead" to "1"), instant = false)
        "reminders" -> Reflex.Do("list_reminders", instant = false)
        "brightness 20" -> change("set_brightness", "level", "20", "Do you want me to dim the screen?")
        "brightness 50" -> change("set_brightness", "level", "50", "Do you want the brightness at half?")
        "brightness 90" -> change("set_brightness", "level", "90", "Do you want me to make the screen brighter?")
        "do not disturb on" -> change("do_not_disturb", "on", "true", "Do you want me to turn on Do Not Disturb?")
        "do not disturb off" -> change("do_not_disturb", "on", "false", "Do you want me to turn off Do Not Disturb?")
        "night mode" -> change("run_routine", "name", "night", "Do you want me to start night mode?")
        "drive mode" -> change("run_routine", "name", "drive", "Do you want me to start drive mode?")
        "normal mode" -> change("run_routine", "name", "normal", "Do you want me to go back to normal mode?")
        else -> null
    }

    /** The one app named in [t], and [t] with "the app" in its place. */
    private fun app(t: String, apps: List<String>): Pair<String, String>? {
        fun find(name: String) = Regex("(?<![\\p{L}\\p{N}])(?:(?:my|the) )?(?:google )?" + Regex.escape(name) + "(?![\\p{L}\\p{N}])(?: app(?:lication)?\\b| browser\\b)?", RegexOption.IGNORE_CASE).find(t)
        val named = apps.distinct().mapNotNull { a -> (find(a) ?: a.takeIf { it.startsWith("Google ", true) && it.length > 10 }?.let { find(it.drop(7)) })?.let { a to it } }
        // "WhatsApp Business" also contains "WhatsApp": the longest name counts, and two different apps are nobody's order
        val best = named.maxByOrNull { it.second.value.length } ?: return null
        if (named.any { it.second.range.first !in best.second.range }) return null
        return best.first to t.replaceRange(best.second.range, THE_APP)
    }

    /** What [said] most likely asks for, or null. [think]: the AI's choice for a sentence and how sure it is. */
    fun understand(said: String, apps: List<String>, think: (String) -> Pair<String, Float>): Reflex.Hit? {
        val t = said.replace('\u2019', '\'').replace(Regex("\\s+"), " ").trim().replace(NAME, "").trimEnd('.', '!', ' ')
        val n = t.split(' ').size
        if (n !in 2..16 || LEAVE.containsMatchIn(t)) return null
        val a = app(t, apps)
        if (a != null) think(a.second).let { (c, sure) -> if (c == "open" && sure >= SURE) return Reflex.Do("open_app", mapOf("name" to a.first), instant = false) }
        val (c, sure) = think(t)
        return if (sure >= SURE) hit(c) else null
    }
}
