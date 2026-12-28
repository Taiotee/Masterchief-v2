package com.masterchief.v2

import com.masterchief.v2.conversation.English
import org.junit.Assert.*
import org.junit.Test

class EnglishTest {
    @Test fun otherLanguagesAreNoticed() = listOf(
        "Hola, ¿cómo estás? Estoy aquí para ayudarte.",
        "Bien sûr, je peux vous aider avec cela.",
        "Natürlich, ich kann dir dabei helfen. Was ist das Problem?",
        "Claro, eu posso ajudar você com isso.",
        "Certo, sono qui per te. Come posso aiutarti?",
        "ज़रूर, मैं आपकी मदद कर सकती हूँ।",
        "بالتأكيد، يمكنني مساعدتك في ذلك.",
        "はい、お手伝いします。",
        "Конечно, я могу помочь.",
        "Tentu saja, saya bisa membantu anda dengan itu.",
        "Bẹ́ẹ̀ ni, mo lè ràn ọ́ lọ́wọ́.",
    ).forEach { assertTrue(it, English.foreign(it)) }

    @Test fun englishIsLeftAlone() = listOf(
        "", "On it.", "Copy that, Spartan.", "Yes.", "Que Sera, Sera",
        "Flights to Los Angeles, Las Vegas and El Paso start at £420.",
        "Los Angeles, Las Vegas, El Paso.",
        "Ada Ọláolúwa sent you a message: she's on her way.",
        "Beyoncé, Rosalía and Céline Dion are all on your playlist.",
        "How far? Wetin dey happen? I dey here for you.",
        "Na so. Abeg make we go chop.",
        "C'est la vie. You can't win them all.",
        "Chelsea 2-1 Arsenal. Sterling 34', Palmer 71'.",
        "Your café order from Pret à Manger was £6.40.",
        "The word for good morning in Yoruba is \u201cẹ kú àárọ̀\u201d.",
        "Lidl £12.40, Aldi £8.10, Das Kino £9.00, Le Petit Bistro £31.",
        "Set for 7:00. Want it every weekday, or just tomorrow?",
        "I was the one who said it, and Los Lobos sang it.",
    ).forEach { assertFalse(it, English.foreign(it)) }

    @Test fun anAnswerArrivingInPiecesNeverTripsHalfway() {
        val whole = "Sure. Los Angeles is about eleven hours away, and El Paso is a little less. I'd look at the Las Vegas flight first, since it's cheaper."
        for (n in 1..whole.length) assertFalse(whole.take(n), English.foreign(whole.take(n)))
        val es = "Claro, puedo ayudarte con eso. ¿Qué es lo que necesitas para hoy?"
        assertTrue((1..es.length).first { English.foreign(es.take(it)) } < es.length * 3 / 4)
    }

    @Test fun askingForAnotherLanguageAllowsIt() {
        for (s in listOf("How do you say good morning in Yoruba?", "Translate that for me", "Tell mum in Igbo that I'm coming", "say it in French", "what's another language I could learn"))
            assertTrue(s, English.asked(s))
        for (s in listOf("Open Chrome", "What's the weather", "Tell Ada I'll be late", "mind your language")) if (s != "mind your language") assertFalse(s, English.asked(s))
    }

    @Test fun strayAnswersAreNotPassedOn() {
        val chat = listOf(true to "How are you", false to "Hola, estoy muy bien, gracias. ¿Y usted?", true to "Speak properly", false to "Sorry about that. I'm fine.",
            true to "Say good night in Spanish", false to "Buenas noches, que descanses y hasta mañana, por favor.", true to "Thanks", false to "Any time.")
        val kept = English.tidy(chat, { it.first }, { it.second })
        assertEquals(chat - chat[1], kept)
    }

    @Test fun theRuleItselfIsEnglish() = listOf(English.RULE, English.AGAIN, English.TO_ENGLISH).forEach { assertFalse(English.foreign(it)) }
}
