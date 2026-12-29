package com.masterchief.v2.conversation

/**
 * Speech gets misheard, and people put it right the way they would with a person: they say it again, or say it
 * differently. Which earlier request do the new words replace? Mostly the AI judges that from the sense of it (the live
 * voice as it passes an order on, otherwise [question]); these rules catch the plain cases at once, so a wrong job stops
 * before it does more. No Android code, so CorrectionsTest checks it on every build.
 */
internal object Corrections {
    /** Only something asked for this recently can still be corrected. */
    const val RECENT_MS = 180_000L

    private fun norm(t: String) = t.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    private const val LEAD = "^(?:(?:no|nope|nah|oh|uh|um|sorry|wait|hey|ok|okay|hold on|actually|please|but|cortana|master chief|chief) )*"
    private const val THAT = "(?:that s|that is|that was|this is|you re|you are|it s|it was)"
    /** "I said Ade", "I meant Sarah", "that's not what I said", "you misheard me". */
    private val SAYS_SO = Regex(
        LEAD + "(?:i (?:just |actually |clearly |only )?(?:said|meant|was saying)(?! (?:to (?:my|him|her|them|you|a|ask|say|tell)|that|it|so|yesterday|earlier)\\b)|" +
            "i (?:didn t|did not|never) (?:say|mean|ask (?:for|you))\\b|" +
            "$THAT not what i (?:said|meant|asked|wanted|was saying)|you (?:misheard|misunderstood|heard (?:me|it|that) wrong|got (?:me|it|that) wrong)|" +
            "(?:scratch|ignore|disregard|strike) (?:that|the last|what)\\b|let me (?:rephrase|correct|say (?:that|it) again|start again)|wrong (?:one|word|name|person|app)\\b)"
    )
    /** Only that it was wrong, without what it should have been. */
    private val NOTHING_NEW = Regex(
        LEAD + "(?:$THAT (?:not what i (?:said|meant|asked|asked for|wanted|was saying)|wrong|not right)|i (?:didn t|did not|never) (?:say|mean|ask for) (?:that|this|it|any of that)|" +
            "you (?:misheard|misunderstood|heard|got)(?: (?:me|it|that))?(?: wrong)?|(?:scratch|ignore|disregard|strike) (?:that|the last(?: one| bit)?|that last(?: one| bit)?)|wrong (?:one|word|name|person|app))$"
    )

    fun marked(said: String) = SAYS_SO.containsMatchIn(norm(said)) || nothingNew(said)
    fun nothingNew(said: String) = NOTHING_NEW.matches(norm(said))

    private val FILLER = setOf("please", "kindly", "now", "just", "ok", "okay", "hey", "no", "nope", "sorry", "cortana", "master", "chief", "can", "could", "will", "would", "you", "for", "me", "i", "said", "meant", "actually", "the", "a", "an")
    private val TOO = Regex("\\b(?:also|too|as well|and|another|again|more|next|back|up|down|on|off|all)\\b")
    /** Two of these are two different things, not one said twice. */
    private val COUNT = Regex("\\b(?:\\d+|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|half|quarter|am|pm|today|tomorrow|tonight|monday|tuesday|wednesday|thursday|friday|saturday|sunday)\\b")

    private fun core(t: String) = norm(t).split(' ').filterNot { it in FILLER }.joinToString(" ")

    /** 1 = the same letters, 0 = nothing alike: a misheard sentence keeps most of its letters. */
    fun alike(a: String, b: String): Double {
        val x = core(a); val y = core(b)
        if (x.isEmpty() || y.isEmpty()) return 0.0
        var row = IntArray(y.length + 1) { it }
        for (i in 1..x.length) {
            val next = IntArray(y.length + 1); next[0] = i
            for (j in 1..y.length) next[j] = minOf(next[j - 1] + 1, row[j] + 1, row[j - 1] + if (x[i - 1] == y[j - 1]) 0 else 1)
            row = next
        }
        return 1 - row[y.length].toDouble() / maxOf(x.length, y.length)
    }

    /** [new] is [old] said again because it came out wrong: nearly the same letters, and nothing that makes it a second request. */
    fun saidAgain(new: String, old: String): Boolean {
        val n = norm(new); val o = norm(old)
        if (core(new) == core(old) || TOO.findAll(n).map { it.value }.toSet() != TOO.findAll(o).map { it.value }.toSet()) return false
        if (COUNT.findAll(n).map { it.value }.toList() != COUNT.findAll(o).map { it.value }.toList()) return false
        return core(new).length >= 10 && alike(new, old) >= 0.8
    }

    /**
     * Which of the earlier requests (oldest first) a correction replaces: those that sound like it, else the last one
     * ([lastWasIt]: nothing else has been said since) with any earlier tries at the same thing.
     */
    fun replaced(new: String, earlier: List<String>, lastWasIt: Boolean): Set<Int> {
        val like = earlier.indices.filter { alike(new, earlier[it]) >= 0.6 }.toSet()
        if (like.isNotEmpty() || !lastWasIt || earlier.isEmpty()) return like
        return earlier.indices.filter { it == earlier.lastIndex || alike(earlier[it], earlier.last()) >= 0.6 }.toSet()
    }

    // ---------------------------------------------------------------- asking the AI

    const val JUDGE = "Someone is giving spoken requests to an assistant on their phone. Speech recognition often gets words wrong, and then they say it again, or differently, " +
        "without announcing it. You are given their earlier requests, numbered, and what they said now. Which earlier requests do the new words REPLACE, because those " +
        "were misheard, or because the person changed or rephrased them? A new, separate request replaces nothing. Neither does an addition, an answer or a remark. " +
        "Reply with the numbers only, separated by commas, or NONE."

    fun question(earlier: List<String>, now: String) =
        "EARLIER REQUESTS:\n" + earlier.mapIndexed { i, t -> "${i + 1}. ${t.replace('\n', ' ').take(300)}" }.joinToString("\n") + "\n\nSAID NOW:\n" + now.replace('\n', ' ').take(400)

    /** The answer to [question]: which of the [n] requests. Anything that isn't just numbers counts as none. */
    fun verdict(answer: String, n: Int): Set<Int> {
        val t = answer.trim().trimEnd('.')
        if (!Regex("\\d+(?:\\s*(?:,|and)\\s*\\d+)*").matches(t)) return emptySet()
        return Regex("\\d+").findAll(t).mapNotNull { it.value.toIntOrNull()?.minus(1) }.filter { it in 0 until n }.toSet()
    }

    /** For the AI doing the job, whenever words may have been spoken. */
    const val RULE = "\n\nCORRECTIONS. The user often speaks, and words get misheard. People correct that naturally, without saying so: they repeat the request with another word or name, " +
        "say it differently, or just give the right word (\"Ade\"). When the latest message is another go at something they said just before, only the latest version counts. " +
        "Work out the whole request from it, do that once, and don't answer, carry out, repeat or mention the misheard version. Within one message, too, the last version counts. " +
        "If something was already done because of the misheard version, say so in a few words, and put it right if the correction clearly calls for that and it can simply be undone. " +
        "A different, additional request is not a correction."

    const val CARRIED_OUT = " [this had already been carried out]"

    /** Added when it's known what the order replaces. */
    fun note(wrong: List<String>): String = if (wrong.isEmpty()) "" else
        "\n\nTHE LATEST MESSAGE CORRECTS what was heard before as: " + wrong.joinToString("; ") { "\"${it.replace('\n', ' ').take(330)}\"" } +
            ". That was wrong, and it was dropped unless it says it was carried out: then say so in a few words, and put it right if the correction calls for that and it can simply be undone. Use it only to work out what the user means now (a name on its own replaces the name in it). Do only the corrected request."
}
