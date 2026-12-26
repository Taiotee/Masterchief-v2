package com.masterchief.v2.local

/**
 * "Open Systems and go to Skills": which of Spartan's own pages was asked for. Opening a page is all this ever leads to;
 * pressing, typing and approving on Spartan's own screens stay with the user. No Android code, so PagesTest checks it.
 */
internal object Pages {
    const val SKILLS = "SKILLS"
    /** The tabs along the bottom. Everything else is a panel in Systems. */
    val TABS = setOf("COMMAND", "CORTANA", "CHIEF", "WEB", "SYSTEMS")

    private const val GO = "(?:open(?: up)?|go(?: back)? to|take me to|bring me to|bring up|navigate to|switch to|show(?: me)?)"
    private const val HOME = "(?:(?:the |your |spartan(?: os)?(?:'s)? )*(?:systems?)(?: (?:page|tab|screen|menu|section))?|spartan(?: os)?(?:'s)? settings|your (?:own )?settings)"
    private fun rx(p: String) = Regex("^(?:$p)$", RegexOption.IGNORE_CASE)
    private val HOME_ONLY = rx("$GO $HOME")
    private val INSIDE = rx("$GO $HOME(?: and| then| and then)? $GO (.+)|$GO (.+?) (?:in|under|inside|on) $HOME")
    private val SKILL_PAGE = rx("$GO (.*\\bskills?.*)")

    /** Names said inside Systems, where they can't mean an app. */
    private val NAMES = mapOf(
        "skills" to SKILLS, "updates" to "UPDATES", "memory" to "MEMORY", "voice" to "VOICE", "notifications" to "NOTIFY", "security" to "SECURITY",
        "email" to "EMAIL", "finance" to "FINANCE", "extras" to "EXTRAS", "connections" to "CONNECTIONS", "automations" to "AUTO", "backdrops" to "BACKDROPS",
        "portraits" to "PORTRAITS", "permissions" to "PHONE", "phone access" to "PHONE", "ai core" to "CORE", "ai providers" to "PROVIDERS",
        "offline commands" to "LOCAL", "smart clean" to "CLEAN", "about" to "ABOUT",
    )

    private fun name(t: String): String? = t.lowercase().trim()
        .replace(Regex("^(?:the|my|your|spartan(?: os)?(?:'s)?) "), "").replace(Regex(" (?:page|tab|screen|menu|section|settings?|panel|list)$"), "").trim()
        .let { n -> NAMES[n] ?: NAMES[n + "s"] }

    /** The page's id, or null when this isn't clearly about one of Spartan's own pages. */
    fun parse(core: String): String? {
        if (HOME_ONLY.matches(core)) return "SYSTEMS"
        INSIDE.matchEntire(core)?.let { m -> return name(m.groupValues[1] + m.groupValues[2]) }
        // "skills" is Spartan's own word, so it needn't be said where they are
        SKILL_PAGE.matchEntire(core)?.let { m -> return name(m.groupValues[1])?.takeIf { it == SKILLS } }
        return null
    }

    // ---------------------------------------------------------------- pressing things on Spartan's own screens

    /** What a page shows when no group is open, and when a model is being picked. */
    const val MAIN = "MAIN"
    const val PICKER = "PICKER"
    /** The pages of Systems with nothing on them that protects the user: voice and sound, look and feel, and the list of pages. */
    private val COMFORT = setOf(MAIN, "VOICE", "LOOK")
    private val GUARDED = Regex(
        "approv|allow|permi|confirm|delet|eras|forget|remov|reset|wipe|clear|send|pay\\b|buy|install|updat|build|unlock|\\block|fingerprint|signature|" +
            "only my voice|enrol|\\bkeys?\\b|token|password|\\bpin\\b|account|wallet|undo", RegexOption.IGNORE_CASE
    )

    /**
     * May the AI press [label] on Spartan's own screen, for the user? Moving between the tabs, always. Switches, only on the comfort
     * pages. Approvals (in the chats, on the Command page, in Updates), security, keys, permissions and deleting: never, those are the user's.
     */
    fun mayPress(tab: String, group: String, label: String): Boolean {
        val l = label.trim()
        if (l.uppercase() in TABS) return true
        if (l.isEmpty()) return false
        if (tab != "SYSTEMS") return false
        return group in COMFORT && !GUARDED.containsMatchIn(l)
    }
}
