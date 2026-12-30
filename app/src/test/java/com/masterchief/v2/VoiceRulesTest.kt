package com.masterchief.v2

import com.masterchief.v2.messages.MessageRules
import com.masterchief.v2.skills.SkillRules
import com.masterchief.v2.voice.VoiceRules
import com.masterchief.v2.voice.VoiceRules.Gate
import com.masterchief.v2.voice.VoiceRules.Who
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceRulesTest {
    private val me = 7; private val other = 9
    /** The first sample says whose voice it is, so the "engine" here only counts. */
    private fun piece(v: Int) = ShortArray(800) { v.toShort() }
    private var t = 0L
    private fun gate(known: Long? = null) = Gate(0.5f, known, { t }) { pcm -> pcm.count { it.toInt() == me }.toFloat() / pcm.count { it.toInt() != 0 }.coerceAtLeast(1) * 0.7f }
    private fun Gate.say(v: Int, n: Int): Int = (1..n).sumOf { t += 50; feed(piece(v), if (v == 0) 0.001f else 0.1f).count { it != null && it[0].toInt() != 0 } }

    @Test fun judges() {
        assertEquals(Who.YOU, VoiceRules.judge(0.6f, 2f, 0.5f, null))
        assertEquals(Who.MAYBE, VoiceRules.judge(0.37f, 2f, 0.5f, null))
        assertEquals(Who.OTHER, VoiceRules.judge(0.25f, 2f, 0.5f, 1_000))
        assertEquals("a short yes from whoever was just talking", Who.MAYBE, VoiceRules.judge(0.25f, 0.4f, 0.5f, 1_000))
        assertEquals(Who.OTHER, VoiceRules.judge(0.25f, 0.4f, 0.5f, null))
        assertEquals(Who.OTHER, VoiceRules.judge(0.25f, 0.4f, 0.5f, 120_000))
        assertEquals("strict", Who.MAYBE, VoiceRules.judge(0.45f, 2f, 1f, null))
        assertEquals("relaxed", Who.YOU, VoiceRules.judge(0.38f, 2f, 0f, null))
        assertEquals(70, VoiceRules.percent(0.42f)); assertEquals(0, VoiceRules.percent(-0.1f)); assertEquals(100, VoiceRules.percent(0.9f))
    }

    @Test fun throughEarbuds() {
        assertEquals("the phone's recording only, basic Bluetooth", Who.MAYBE, VoiceRules.judge(VoiceRules.viaEarbuds(0.30f, null, 1f, true), 2f, 0.5f, null))
        assertEquals("good Bluetooth sounds nearly like the phone", Who.OTHER, VoiceRules.judge(VoiceRules.viaEarbuds(0.30f, null, 1f, false), 2f, 0.5f, null))
        assertEquals("the user, known through these earbuds", Who.YOU, VoiceRules.judge(VoiceRules.viaEarbuds(0.39f, 0.73f, 0.53f, true), 2f, 0.5f, null))
        assertEquals("somebody else through the same earbuds", Who.OTHER, VoiceRules.judge(VoiceRules.viaEarbuds(0.15f, 0.45f, 0.53f, true), 2f, 0.5f, null))
    }

    @Test fun basicBluetoothIsRecognised() {
        fun tone(vararg hz: Pair<Double, Double>) = ShortArray(16000) { i -> hz.sumOf { (f, a) -> a * kotlin.math.sin(2 * Math.PI * f * i / 16000) }.toInt().toShort() }
        assertEquals(true, VoiceRules.narrow(tone(800.0 to 8000.0))); assertEquals(false, VoiceRules.narrow(tone(800.0 to 8000.0, 5500.0 to 200.0)))
        assertEquals(false, VoiceRules.narrow(ShortArray(16000))); assertEquals(false, VoiceRules.narrow(ShortArray(10)))
    }

    @Test fun whatWasSaidWhileConnecting() {
        fun l(vararg p: Pair<Int, Float>) = p.flatMap { (n, v) -> List(n) { v } }
        val q = 0.001f; val v = 0.05f
        assertEquals(null, VoiceRules.saidMeanwhile(emptyList())); assertEquals(null, VoiceRules.saidMeanwhile(l(60 to q)))
        assertEquals("only the end of her name", null, VoiceRules.saidMeanwhile(l(5 to v, 60 to q)))
        assertEquals("her name, a breath, the question", 16, VoiceRules.saidMeanwhile(l(5 to v, 15 to q, 30 to v)))
        assertEquals("straight on after her name", 0, VoiceRules.saidMeanwhile(l(40 to v, 10 to q)))
        assertEquals("a bump", null, VoiceRules.saidMeanwhile(l(20 to q, 2 to v, 30 to q)))
    }

    @Test fun everyWordOfTheUserGetsThrough() {
        val g = gate(); g.say(0, 20)
        assertEquals(60, g.say(me, 60)); assertEquals(Who.YOU, g.who)
    }

    @Test fun shortAnswersGetThroughAtTheirEnd() {
        val g = gate(); g.say(0, 20)
        assertEquals(6, g.say(me, 6) + g.say(0, 10))
    }

    @Test fun nobodyElseGetsThrough() {
        val g = gate(); g.say(0, 20)
        assertEquals(0, g.say(other, 200)); assertTrue(g.turnedAway != null)
        g.say(0, 20)
        assertEquals(0, g.say(other, 6) + g.say(0, 10))
    }

    @Test fun theTvCarryingOnIsCutOffAndTheUserIsHeardOverIt() {
        val g = gate(); g.say(0, 20); g.say(me, 40)
        assertTrue(g.say(other, 200) < 80)
        assertEquals(Gate.State.SHUT, g.state)
        assertTrue(g.say(me, 60) >= 44)
    }

    @Test fun ownVoiceComingBackIsNotSpeech() {
        val g = gate(); repeat(50) { t += 50; assertEquals(listOf<ShortArray?>(null), g.feed(piece(other), 0.1f, audible = false)) }
        assertEquals(Gate.State.QUIET, g.state)
    }

    @Test fun aBrokenEngineNeverLocksTheUserOut() {
        val g = Gate(0.5f, null, { 0L }) { null }
        repeat(10) { g.feed(piece(0), 0.001f) }
        assertEquals(20, (1..20).sumOf { g.feed(piece(me), 0.1f).count { p -> p != null && p[0].toInt() == me } })
        assertFalse(g.who == Who.YOU)
    }

    @Test fun featuresIgnoreLoudness() {
        val noise = java.util.Random(1)
        val a = ShortArray(16000) { noise.nextInt(6000).toShort() }
        val b = ShortArray(16000) { (a[it] * 4).toShort() }
        val x = VoiceRules.features(a); val y = VoiceRules.features(b)
        assertEquals(100 * VoiceRules.BANDS, x.size)
        assertTrue(VoiceRules.dot(VoiceRules.unit(x), VoiceRules.unit(y)) > 0.99f)
        assertEquals(0, VoiceRules.features(ShortArray(500)).size)
    }

    @Test fun theSuggestedWordsApprove() {
        for (sensitive in listOf(false, true)) assertEquals(MessageRules.Decision.SEND, MessageRules.decide(VoiceRules.SURE_SEND, "Sarah", true, sensitive))
        val d = SkillRules.decide("Cortana, I approve the morning brief skill, please", listOf(SkillRules.Item(1, "Morning brief", "every day at 8", false)), 1, true, "", other = false)
        assertTrue("$d", d is SkillRules.Decision.Approve)
    }
}
