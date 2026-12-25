package com.masterchief.v2.local

/**
 * How commands sound, for listening without the internet. The offline voice file is small: listening freely it writes
 * "helping watts have" for "open WhatsApp", a name it doesn't even know. Expecting only these whole sentences, with app
 * names spelt the way they sound, it gets short commands right. No Android code, so SpokenTest checks it on every build.
 */
internal object Spoken {

    /** App names the voice file doesn't know, or writes differently, in words it does know. */
    private val SOUNDS = mapOf(
        "whatsapp" to listOf("what's app", "what's up"), "whatsappbusiness" to listOf("what's app business"), "wabusiness" to listOf("what's app business"),
        "opay" to listOf("oh pay", "o pay"), "tiktok" to listOf("tick tock"), "youtube" to listOf("youtube", "you tube"), "ytmusic" to listOf("youtube music"),
        "gmail" to listOf("gmail", "g mail"), "snapchat" to listOf("snap chat"), "palmpay" to listOf("palm pay"), "chatgpt" to listOf("chat g p t"),
        "linkedin" to listOf("linked in"), "truecaller" to listOf("true caller"), "gtbank" to listOf("g t bank"), "spartanos" to listOf("spartan", "spartan o s"), "x" to listOf("x", "twitter"),
    )

    /** The ways an app's name may be said. */
    fun names(label: String): List<String> {
        val id = label.lowercase().filter { it.isLetterOrDigit() }
        fun words(t: String) = t.lowercase().replace('\u2019', '\'').split(Regex("[^a-z']+")).filter { it.isNotEmpty() }
        val split = words(label.replace(Regex("(?<=[a-z])(?=[A-Z])"), " "))
        // digits and other alphabets can't be spelt this way
        val plain = if (label.any { it.isDigit() || it.isLetter() && it.lowercaseChar() !in 'a'..'z' }) emptyList() else listOf(words(label), split).filter { it.size in 1..4 }.map { it.joinToString(" ") }
        return (SOUNDS[id].orEmpty() + plain).distinct()
    }

    private val ONES = listOf("one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve")
    private val MINUTES = ONES + listOf("fifteen", "twenty", "twenty five", "thirty", "forty", "forty five", "fifty")

    /** What to expect → the command it means. */
    fun phrases(apps: List<String>, learned: List<String>): Map<String, String> {
        val out = linkedMapOf<String, String>()
        fun same(vararg p: String) = p.forEach { out[it] = it }

        val byName = linkedMapOf<String, MutableSet<String>>()
        apps.forEach { a -> names(a).forEach { byName.getOrPut(it) { linkedSetOf() } += a } }
        byName.forEach { (said, which) ->
            // two apps that sound the same: don't guess
            if (which.size == 1) for (v in listOf("open", "please open", "can you open", "launch")) out["$v $said"] = "open ${which.first()}"
        }
        same("what's my battery", "what is my battery", "battery", "how much battery do i have", "how much battery is left", "battery level", "check my battery", "what's my battery level",
            "what time is it", "what's the time", "tell me the time", "what's the date", "what's today's date", "what day is it",
            "how much storage do i have left", "how much space do i have left")
        same("turn on do not disturb", "do not disturb on", "do not disturb", "turn off do not disturb", "do not disturb off")
        for (m in listOf("night", "drive", "normal")) same("$m mode", "turn on $m mode", "start $m mode", "switch to $m mode")
        same("turn off night mode", "turn off drive mode")
        same("full brightness", "set brightness to maximum", "set brightness to minimum", "set brightness to automatic")
        out["full brightness"] = "brightness full"
        for (n in listOf("ten", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety", "a hundred"))
            for (p in listOf("", " percent")) same("set brightness to $n$p", "set the brightness to $n$p", "brightness $n$p")
        same("what are my reminders", "read my reminders", "list my reminders", "what are my notifications", "read my notifications", "any new notifications", "any new messages",
            "read my texts", "read my latest text", "read my text messages", "any missed calls", "who called me", "read my missed calls",
            "what's on my calendar", "what's on my calendar today", "go home", "go back")
        same("what can you do offline", "what can you do without internet", "what can you do without the internet")
        for (n in MINUTES) same("set a timer for $n ${if (n == "one") "minute" else "minutes"}", "start a timer for $n ${if (n == "one") "minute" else "minutes"}", "$n minute timer")
        for (h in ONES) for (m in listOf("", " fifteen", " thirty", " forty five")) for ((say, mean) in listOf("" to "", " a m" to " am", " p m" to " pm"))
            for (v in listOf("set an alarm for", "wake me up at")) out["$v $h$m$say"] = "$v $h$m$mean"
        learned.forEach { out.putIfAbsent(it, it) }
        return out
    }

    /** Words in no command, so that sentences with them aren't bent into one. */
    val OTHERS = listOf("don't", "do", "not", "never", "and", "then", "send", "message", "call", "tell", "play", "search", "for", "delete", "close", "why", "who", "is", "the", "to", "[unk]")

    /** Answers to "Shall I save it?" */
    val ANSWERS = listOf("yes", "yes please", "yeah", "okay", "yes save it", "save it", "yes set it", "go ahead", "do it", "correct", "no", "no thanks", "no don't", "cancel", "cancel it", "never mind", "stop", "[unk]")

    /** The command in [heard], or null unless it is exactly one of [phrases]: "[unk] open chrome" may have been "don't open Chrome". */
    fun command(heard: String, phrases: Map<String, String>): String? = phrases[heard.trim()]

    /** Small slips of the offline ear in a reminder: "and ten minutes" for "in ten minutes". It is read back before saving. */
    fun mend(rough: String): String = if (!Regex("\\bre ?mind", RegexOption.IGNORE_CASE).containsMatchIn(rough)) rough else rough
        .replace(Regex("^.*?\\bremind(?:ed)? (?:me|be|me to me)\\b", RegexOption.IGNORE_CASE), "remind me")
        .replace(Regex("\\b(?:and|an|on|and in)(?= (?:\\S+|\\S+ty \\S+) (?:minutes?|hours?)$)", RegexOption.IGNORE_CASE), "in")
}
