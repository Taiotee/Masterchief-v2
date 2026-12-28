package com.masterchief.v2.conversation

/**
 * Cortana and Chief answer in English, whatever they think they heard, unless the user asks for another language.
 * The AI is told so ([RULE]), and Spartan also checks the answer itself. No Android code, so EnglishTest checks it on every build.
 */
internal object English {
    const val RULE = "\n\nLANGUAGE: Always answer the user in English, and only in English. The user speaks English, with a Nigerian accent and sometimes " +
        "a little Pidgin. If their words seem to be in another language, they were misheard: never answer in that language. Work out the English they " +
        "meant or, if you can't tell, ask them in English to say it again. If earlier replies are in another language, that was a mistake: don't copy it. " +
        "Use another language only for the exact words the user asks to have translated or said in it, and for messages to other people, which stay " +
        "in the language the user wants."

    /** Given to the live voice when it slipped, after its answer was cut off. */
    const val AGAIN = "[SPARTAN OS] This isn't from the user. Your last answer was not in English, so they didn't hear it. Give that answer again now, " +
        "in English only. If you couldn't make out what they said, ask them in English to say it again. Don't mention this note."

    const val TO_ENGLISH = "Put this answer into plain, natural English. Keep names, numbers and links exactly as they are. Add nothing and leave " +
        "nothing out. Output only the English answer."

    // words that hardly ever turn up in English, so three of them settle it
    private val OTHER = (
        "que el los las una por para con está es pero como más muy qué sí usted hola gracias puedo estoy del al lo se cómo estás " +
        "le les des une est pas vous je nous avec pour dans qui sur bonjour merci mais c'est j'ai et du ce suis peux " +
        "não você uma com isso obrigado eu em os são posso " +
        "der das und ist nicht ich sie ein eine mit für auf wie wir dir dich zu den kann guten " +
        "il che per sono di come ciao grazie ho sei della " +
        "het een niet ik je dat voor zijn " +
        "yang saya anda dengan untuk ini itu tidak ada bisa apa adalah akan " +
        "ang ng mga ko mo ay ako ikaw kwa habari sana wewe " +
        "ni ti mo awon fun pelu bawo wa ninu ba ina kai ce yana zan " +
        "bir ve bu için ne ben sen çok var nie się jest jak czy"
        ).split(" ").toSet()
    private val ENGLISH = (
        "the and of to is it it's you i'm that this for with your my are be can can't have has was not we they he she but at from what just if " +
        "do does did don't let let's here there how yes ok okay all now get got when where who any about would could i'll you're there's an as by"
        ).split(" ").toSet()

    /** "Los Angeles", "Le Mans", "El Paso": names, not another language. */
    private val PLACE = Regex("\\b(?:Los|Las|El|La|Le|Les|Del|San|Das|Der|Die)\\s+\\p{Lu}[\\p{L}']*")

    /** Clearly not English? Unsure counts as English, so names, places and a borrowed phrase never set it off. */
    fun foreign(text: String): Boolean {
        val letters = text.count { it.isLetter() }
        if (letters < 3) return false
        val otherAlphabet = text.count { it.isLetter() && Character.UnicodeScript.of(it.code) != Character.UnicodeScript.LATIN }
        if (otherAlphabet >= 3 && otherAlphabet * 10 > letters * 4) return true
        val words = text.replace(PLACE, " ").lowercase().replace('’', '\'').split(Regex("[^\\p{L}\\p{M}']+")).map { it.trim('\'') }.filter { it.isNotEmpty() }
        val other = words.count { it in OTHER || (it.length > 1 && it.any { c -> c.code > 0x7f }) }
        val english = words.count { it in ENGLISH }
        return other >= 3 && other >= 2 * english && other * 4 >= words.size
    }

    private val ASKED = Regex(
        "\\btranslat|\\bpronounc|\\b(?:another|different|other|foreign|my|your|their|his|her) languages?\\b|\\b(?:learn|teach me) (?:a |some )?languages?\\b|" +
            "\\b(?:spanish|french|german|italian|portuguese|dutch|arabic|chinese|mandarin|cantonese|japanese|korean|hindi|urdu|punjabi|bengali|tamil|russian|" +
            "ukrainian|polish|turkish|greek|latin|swahili|yoruba|igbo|hausa|pidgin|edo|efik|ibibio|tiv|fulani|twi|zulu|afrikaans|somali|amharic|romanian|" +
            "czech|swedish|norwegian|danish|finnish|hebrew|persian|farsi|thai|vietnamese|indonesian|malay|tagalog|filipino|welsh|irish|gaelic)\\b",
        RegexOption.IGNORE_CASE)

    /** Did the user bring up another language themselves? */
    fun asked(said: String) = ASKED.containsMatchIn(said)

    /** Leaves out answers that slipped into another language, so they aren't copied. What the user asked for in one stays. */
    fun <T> tidy(items: List<T>, byUser: (T) -> Boolean, text: (T) -> String): List<T> {
        var askedAgo = 9
        return items.filter { i ->
            if (byUser(i)) { askedAgo = if (asked(text(i))) 0 else askedAgo + 1; true }
            else askedAgo <= 2 || !foreign(text(i))
        }
    }
}
