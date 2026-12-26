package com.masterchief.v2

import com.masterchief.v2.local.BrainNet
import com.masterchief.v2.local.BrainRules
import com.masterchief.v2.local.Reflex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Spartan's own small AI, run exactly as on the phone, on everyday sentences it wasn't taught. Runs on every build. */
class BrainTest {
    companion object { private val net by lazy { BrainNet(File("../brain/brain-1.bin").readBytes()) } }
    private val apps = listOf("Chrome", "WhatsApp", "WhatsApp Business", "YouTube", "TikTok", "Calculator", "Camera", "Facebook", "Photos", "Instagram", "Google Maps", "Gmail",
        "Settings", "Spotify", "Telegram", "Calendar", "Clock", "Phone", "Messages", "Music")
    private fun ask(t: String) = BrainRules.understand(t, apps, net::choose)
    private fun name(h: Reflex.Hit?) = when (h) {
        is Reflex.Do -> if (h.tool == "open_app") "open ${h.args["name"]}" else h.tool
        is Reflex.Ask -> h.tool + " " + h.args.values.joinToString()
        else -> "none"
    }

    private fun score(cases: String): Triple<Int, Int, List<String>> {
        var right = 0; var acted = 0; val miss = mutableListOf<String>()
        cases.trim().lines().forEach { l ->
            val (said, want) = l.split('|').map { it.trim() }
            val got = name(ask(said))
            if (got == want) right++ else { miss += "$said => $got (not $want)"; if (got != "none") acted++ }
        }
        return Triple(right, acted, miss)
    }

    @Test fun meaningsComeOutAsPublished() {
        fun dot(a: String, b: String) = net.meaning(a).zip(net.meaning(b)).sumOf { (x, y) -> (x * y).toDouble() }
        assertEquals(0.755, dot("A man is eating food.", "A man is eating a piece of bread."), 0.02)
        assertEquals(-0.105, dot("A man is eating food.", "The girl is carrying a baby."), 0.03)
        net.choose("café naïve résumé!").let { assertEquals("none", it.first); assertEquals(0.638f, it.second, 0.03f) }
    }

    @Test fun understandsEverydayWords() {
        val (right, acted, miss) = score(WANTED)
        println("Own AI: $right of ${WANTED.trim().lines().size} understood, $acted wrong\n  " + miss.joinToString("\n  "))
        assertTrue(miss.joinToString("\n"), right >= WANTED.trim().lines().size * 0.88 && acted <= 2)
    }

    @Test fun staysOutOfEverythingElse() {
        val wrong = LEFT.trim().lines().map { it.trim() }.filter { ask(it) != null }
        println("Own AI: acted on ${wrong.size} of ${LEFT.trim().lines().size} it should leave: $wrong")
        // a change is only ever offered, and a lookup or an app opening does no harm
        assertTrue("$wrong", wrong.size <= 3)
    }

    @Test fun everyChangeIsAskedFirst() {
        for (c in net.commands.filter { it != "none" && it != "open" }) {
            val h = BrainRules.understand("something or other", emptyList()) { c to 0.99f }
            assertTrue(c, if (Regex("brightness|disturb|mode").containsMatchIn(c)) h is Reflex.Ask && h.question.endsWith("?") else h is Reflex.Do && !h.instant)
        }
        assertNull("not sure enough", BrainRules.understand("something or other", emptyList()) { "night mode" to 0.4f })
        for (s in listOf("don't open whatsapp", "open whatsapp and send ada hello", "send ada a text", "delete my photos", "pay my bill", "turn off the wifi", "hello"))
            assertNull(s, BrainRules.understand(s, apps) { "open" to 0.99f })
    }

    @Test fun picksTheAppThatWasNamed() {
        fun app(t: String) = name(BrainRules.understand(t, apps) { (if ("the app" in it) "open" else "none") to 0.9f })
        assertEquals("open WhatsApp Business", app("bring up whatsapp business for me"))
        assertEquals("open WhatsApp", app("bring up my whatsapp"))
        assertEquals("open Google Maps", app("let me see maps"))
        assertEquals("two apps", "none", app("is telegram better than whatsapp"))
        assertEquals("not a name inside a word", "none", app("a chromed bumper"))
    }

    private val WANTED = """
        could you put whatsapp up for me | open WhatsApp
        let me see my youtube | open YouTube
        i want to check my chrome browser | open Chrome
        get me into tiktok | open TikTok
        i need my calculator | open Calculator
        show me the camera please | open Camera
        pull up instagram for me | open Instagram
        can you get google maps going | open Google Maps
        would you mind opening telegram | open Telegram
        i feel like listening on spotify, bring it up | open Spotify
        quickly show my gmail | open Gmail
        let's have a look at facebook | open Facebook
        my screen is too bright | set_brightness 20
        this screen is burning my eyes | set_brightness 20
        could you darken things a little | set_brightness 20
        make the screen brighter | set_brightness 90
        i'm outside and can't read the screen | set_brightness 90
        put the brightness halfway | set_brightness 50
        i don't want anybody disturbing me | do_not_disturb true
        nobody is to disturb me for a while | do_not_disturb true
        make my phone quiet for a meeting | do_not_disturb true
        you can let calls come through again | do_not_disturb false
        okay you can start ringing again | do_not_disturb false
        i'm going to sleep now | run_routine night
        i'm turning in for the night | run_routine night
        i'm behind the wheel now | run_routine drive
        i've finished driving | run_routine normal
        i just woke up | run_routine normal
        is my phone about to die | battery
        how's my battery doing | battery
        do i need my charger | battery
        am i running out of space | storage
        have i got room for a big download | storage
        what's the hour now | time
        could you say what time it is | time
        do you know what day we're on | date
        is it monday or tuesday today | date
        anything new for me | get_notifications
        what has come in on my phone | get_notifications
        who tried to reach me by phone | get_call_log
        did my phone ring while i was out | get_call_log
        what am i doing today | get_calendar
        what's lined up for me today | get_calendar
        have i got appointments | get_calendar
        what did i ask you to remind me about | list_reminders
        which reminders are pending | list_reminders
        read my new texts | get_text_messages
        any fresh sms | get_text_messages
    """
    private val LEFT = """
        i'm hungry
        tell me a story
        what's the capital of france
        send ada a message that i'm late
        call my brother
        delete all my photos
        turn off the wifi
        don't open whatsapp
        who won the match yesterday
        i love this song
        open whatsapp and send ada a hello
        buy me some airtime
        book a taxi for me
        what do you think about bitcoin
        is ada coming today
        my battery charger is broken
        i was driving yesterday when it rained
        never mind
        lock the front door
        how do i cook rice
        transfer money to my sister
        the time has come for a change
        do you know any good films
        what is the biggest country in africa
        let john know i'll be late
        get rid of my downloads
        please do not open facebook
        that song was great
        is gold a good investment
        will john be at the meeting
        the torch battery ran out
        how do you make tea
        i was awake all night
        it is a bright sunny day
        the light went off in our street
        my mum is asleep
        chrome is a kind of metal
        i don't like instagram
    """
}
