package com.masterchief.v2.local

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/**
 * What the offline conversation may be asked, and what is made of its answers. The model is small: it will say "sure, I've
 * turned it on" when it can't, and make up a score. So orders and live matters never reach it, and an answer that claims
 * to have done something isn't passed on. No Android code, so TalkRulesTest checks these rules on every build.
 */
internal object TalkRules {
    const val CANT_DO = "I can't do that without the internet."
    const val CANT_KNOW = "I can't look that up without the internet."
    const val GET_HELP = "This needs a person, not me. Call your emergency number now, or get someone near you to help."
    const val TOO_RISKY = "I could get that wrong offline, and a mistake there could hurt you. Ask someone who knows, like a pharmacist or a mechanic, or ask me again when the internet is back."
    private const val CHECK = " That's from memory, so check it before you rely on it."
    /** The most tokens it may write, and hold in all. */
    const val MOST = 110
    const val ROOM = 1536

    fun instructions(chief: Boolean): String = "<|startoftext|><|im_start|>system\n" +
        (if (chief) "You are Master Chief, a calm, brief, dependable soldier living on the user's phone as an assistant. "
        else "You are Cortana, a warm, quick-witted assistant living on the user's phone. ") +
        "Answer from your own knowledge in one to three short spoken sentences. Plain words, no lists or formatting. Always answer in English, unless asked to translate. " +
        "You can explain things, give everyday advice, do simple sums, write short texts and chat. " +
        "Right now you are offline: you can't see news, scores, prices or weather, and you can't do anything on the phone or send messages. Say so briefly if asked for that. " +
        "If you don't know a person or a fact, say you don't know. Never make one up.<|im_end|>\n"

    private fun plain(t: String, most: Int) = t.replace("<|", "< |").replace(Regex("\\s+"), " ").trim().take(most)

    /** [before]: what was said just now, oldest first; true = the user. */
    fun chat(before: List<Pair<Boolean, String>>, said: String): String = buildString {
        before.takeLast(6).dropWhile { !it.first }.forEach { (user, t) -> append("<|im_start|>").append(if (user) "user" else "assistant").append('\n').append(plain(t, 300)).append("<|im_end|>\n") }
        append("<|im_start|>user\n").append(plain(said, 600)).append("<|im_end|>\n<|im_start|>assistant\n")
    }

    private val I = RegexOption.IGNORE_CASE
    private val POLITE = Regex("^(?:(?:hey|hi|ok|okay|please|now|just|and|then|so|cortana|chief|master chief|spartan|can you|could you|would you|will you|i want you to|i need you to|i'd like you to|go ahead and)\\b[, ]*)+", I)
    private val ORDER = Regex(
        "^(?:turn|switch|open|launch|send|call(?! me\\b)|ring|dial|phone|text|message|email|whatsapp|set|remind|wake me|play(?! (?:a |the )?(?:game|word game|quiz|riddle))|pause|resume|delete|erase|remove|clear|close|" +
            "pay|buy|order|book|transfer|install|uninstall|update|download|upload|google|browse|check my|check the|check for|read my|read out my|show me my|show my|take (?:a |me )|go to|go back|scroll|tap|press|swipe|" +
            "navigate|schedule|cancel|mute|unmute|record|share|post|reply|forward|unlock|lock|restart|reboot|find my|save|put|create a (?:skill|reminder|note|calendar)|add (?!\\d)(?!up)|activate|deactivate|enable|disable|run )\\b", I)
    private val LIVE = Regex(
        "\\b(?:news|headlines?|weather|forecast|raining|temperature outside|traffic|exchange rate|stock price|share price|price of|cost of living now|trending)\\b|" +
            "\\bwho (?:won|is winning|scored)\\b.*\\b(?:last night|yesterday|today|tonight|match|game|race|fight|election)\\b|\\b(?:latest|current|live) (?:score|scores|result|results|price|prices|news|version)\\b|" +
            "\\bhow much is (?:bitcoin|ethereum|the dollar|the pound|the euro|the naira|petrol|gold)\\b|\\bwhat(?:'s| is) (?:on tv|happening|going on in)\\b|\\bopening (?:hours|times)\\b|\\bis .{2,30} open (?:now|today)\\b|\\bnear me\\b", I)
    private val MINE = Regex("\\b(?:do i have (?:any|new|a)|have i got (?:any|new|a)|did i get|my (?:last |latest |new |unread )*(?:messages?|emails?|calendar|appointments?|notifications?|balance|bank|account|wallet|photos?|files?|reminders?|missed calls?))\\b", I)
    private val DANGER = Regex("\\b(?:can'?t breathe|cannot breathe|not breathing|chest pain|heart attack|having a stroke|overdos|unconscious|won'?t wake up|bleeding (?:badly|a lot|heavily)|kill myself|suicid|end my life|harm myself|hurt myself|swallowed (?:bleach|poison|a battery))", I)
    private val CAREFUL = Regex("\\b(?:medicines?|medication|tablets?|pills?|dose|dosage|ibuprofen|paracetamol|antibiotics?|pregnan\\w*|symptoms?|allerg\\w*|burns?|poison\\w*|fever|blood pressure|diabet\\w*|legal|lawyer|visa|tax(?:es)?|invest\\w*|loans?)\\b|^(?:do you know )?who(?:'s| is| was) (?!there\\b|it\\b|that\\b)", I)
    private val RISKY = Regex("\\b(?:jump[- ]?start\\w*|wiring|rewire|fuse ?box|electric shock|gas leak|smell gas|boiler|dose|dosage|how (?:much|many) (?:ibuprofen|paracetamol|aspirin|tablets|pills|medicine)|mushrooms? .*(?:eat|edible|safe)|eat .*mushrooms?|" +
        "mix .*(?:bleach|ammonia|medicines?|medication|tablets|pills)|(?:take|use) .{0,30}\\bwith (?:ibuprofen|paracetamol|aspirin|alcohol|antibiotics|my medication))\\b", I)
    private val WORD_ENOUGH = setOf("hello", "hi", "hey", "thanks", "why", "how", "goodnight", "help")

    /** An answer that must not come from the model, or null when it may be asked. */
    fun instead(said: String): String? {
        val t = said.trim()
        if (DANGER.containsMatchIn(t)) return GET_HELP
        val order = t.replace(POLITE, "")
        return when {
            ORDER.containsMatchIn(order) || MINE.containsMatchIn(t) -> CANT_DO
            LIVE.containsMatchIn(t) -> CANT_KNOW
            RISKY.containsMatchIn(t) -> TOO_RISKY
            else -> sum(t)
        }
    }

    /** Enough to answer? A stray word is more likely a noise in the room. */
    fun worth(said: String): Boolean {
        val w = said.lowercase().split(Regex("[^\\p{L}\\p{N}']+")).filter { it.isNotEmpty() }
        return w.size >= 2 || (w.size == 1 && w[0] in WORD_ENOUGH)
    }

    // ---- sums: worked out, not guessed
    private const val N = "(-?\\d[\\d,]*(?:\\.\\d+)?)"
    private val PERCENT = Regex("$N ?(?:%|percent|per cent) of (?:£|\\$|€|₦)?$N", I)
    private val SUM = Regex("^(?:what(?:'s| is)|how much is|calculate|work out)? ?$N ?(\\+|plus|-|minus|x|\\*|×|times|multiplied by|/|÷|divided by|over) ?$N ?[?.=]*$", I)
    private fun number(t: String) = BigDecimal(t.replace(",", ""))
    private fun show(b: BigDecimal) = b.setScale(4, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

    fun sum(said: String): String? = runCatching {
        val t = said.trim()
        PERCENT.find(t)?.takeIf { m -> t.substring(m.range.last + 1).trim(' ', '?', '.').isEmpty() }?.let { m ->
            val (a, b) = m.destructured
            return "$a percent of $b is ${show(number(a).multiply(number(b)).divide(BigDecimal(100)))}."
        }
        val (a, op, b) = SUM.find(t)?.destructured ?: return null
        val x = number(a); val y = number(b)
        val r = when (op.lowercase()) {
            "+", "plus" -> x + y
            "-", "minus" -> x - y
            "/", "÷", "divided by", "over" -> if (y.signum() == 0) return "You can't divide by zero." else x.divide(y, MathContext.DECIMAL64)
            else -> x.multiply(y)
        }
        "That's ${show(r)}."
    }.getOrNull()

    // ---- the answer
    private val CLAIM = Regex(
        "\\bI(?:'ve| have|'ll| will|'m| am)(?: just| now| already| going to)? (?:sen[dt]|sending|set(?:ting)?|turn(?:ed|ing)?|switch(?:ed|ing)?|open(?:ed|ing)?|call(?:ed|ing)?|book(?:ed|ing)?|order(?:ed|ing)?|schedul(?:e|ed|ing)|" +
            "add(?:ed|ing)?|sav(?:e|ed|ing)|delet(?:e|ed|ing)|play(?:ed|ing)?|remind(?:ed|ing)?|look(?:ed|ing)? (?:it|that|this) up|search(?:ed|ing)?|check(?:ed|ing)? (?:the|your|online))\\b|" +
            "\\b(?:let me|allow me to) (?:turn|open|send|call|set|check|look|search|play|book|order|remind)\\b|^(?:okay|ok|sure|done|alright)[,.! ]+(?:turning|opening|sending|calling|setting|playing|booking)\\b", I)

    /** What to say, or null when nothing usable came out. */
    fun answer(said: String, raw: String): String? {
        var t = raw.replace(Regex("<\\|[^|>]*\\|>"), " ").replace(Regex("[*_`#]+"), "").replace(Regex("(?m)^\\s*(?:[-•]|\\d+[.)])\\s+"), "").replace(Regex("\\s+"), " ").trim()
        // cut off in the middle: end with the last whole sentence
        if (t.isNotEmpty() && t.last() !in ".!?…\"”')") t.indexOfLast { it in ".!?" }.let { if (it > 20) t = t.take(it + 1) else t += "…" }
        if (t.none { it.isLetterOrDigit() }) return null
        if (CLAIM.containsMatchIn(t) && !Regex("\\b(?:write|text to|message to|draft|translate|story|poem|say)\\b", I).containsMatchIn(said)) return CANT_DO
        return if (CAREFUL.containsMatchIn(said)) t + CHECK else t
    }
}
