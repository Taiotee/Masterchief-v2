package com.masterchief.v2.voice

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The new wake word (trial), in three steps: is there any sound, could it be "Cortana" or "Chief" ([TinyEar]), and only
 * then the full speech check on the last two seconds. In a quiet room nothing but the first step runs. No Android code:
 * WakeStepsTest checks it on every build. The limits were chosen on 5,600 test recordings.
 */
internal class WakeSteps(private val ear: TinyEar, private val full: Full, private val locked: Boolean, private val at: Limits = Limits()) {
    /** Scores of the tiny listener: [sure] is enough by itself, above [start] the full check runs, and [agree] is needed for it to count. Cortana, Chief. */
    class Limits(val sure: FloatArray = floatArrayOf(2f, 6f), val start: FloatArray = floatArrayOf(-2f, -5f), val agree: FloatArray = floatArrayOf(-2f, -5f), val after: Int = 12)
    enum class Who { CORTANA, CHIEF }
    /** [clip]: what was said, for the voice check (only with [locked]). */
    class Hit(val who: Who, val why: String, val clip: ShortArray?)

    /** Today's full speech check. */
    interface Full {
        /** Forgets what it heard before. */
        fun fresh()
        /** Who was called, if anyone, and the words it heard. */
        fun feed(chunk: ShortArray): Pair<Who, String>?
    }

    var total = 0L; private set
    /** How many tenths of a second went through the full check. */
    var checked = 0L; private set

    private var now = 0L
    private var floor = -1f                     // how loud the room is by itself
    private var hang = 0
    private var hearing = false
    private val ring = ArrayDeque<ShortArray>()      // the last two seconds, before this moment
    private val scores = ArrayDeque<FloatArray>()    // the highest of each tenth of a second
    private var open = false
    private var until = 0L
    private var blocked = -1L
    private var said: Pair<Who, String>? = null
    private var saidAt = 0L
    // for the voice check: the phrase so far, and a name waiting for its end
    private val phrase = ArrayDeque<ShortArray>()
    private var pause = 0
    private var waiting: Pair<Who, String>? = null
    private var waited = 0

    /** Takes in a tenth of a second (16 kHz). */
    fun feed(chunk: ShortArray): Hit? {
        now++; total++
        var e = 0.0
        for (v in chunk) e += v.toDouble() * v
        val loud = sqrt(e / max(1, chunk.size)).toFloat()
        floor = if (floor < 0 || loud < floor) loud else floor + min(.02f * floor + .05f, loud - floor)
        val sound = loud > 1.5f * floor + 4
        hang = if (sound) 15 else hang - 1
        if (locked) {
            pause = if (sound) 0 else pause + 1
            phrase.addLast(chunk)
            while (phrase.size > 50 || (pause >= 8 && waiting == null && phrase.size > 5)) phrase.removeFirst()
        }

        // step 1: any sound?
        if (hang > 0) {
            if (!hearing) {      // the tiny listener catches up with what it slept through
                hearing = true; ear.reset(); scores.clear()
                ring.forEach { scores.addLast(top(it)) }
            }
            scores.addLast(top(chunk))
        } else { hearing = false; scores.addLast(NONE) }
        while (scores.size > 35) scores.removeFirst()

        var who: Pair<Who, String>? = null
        if (now >= blocked) {
            // step 2: could it be a name? So clearly that nothing more is needed?
            val c = scores.last()[0]; val m = scores.last()[1]
            if (c > at.sure[0] || m > at.sure[1]) who = if (c - at.sure[0] >= m - at.sure[1]) Who.CORTANA to "Cortana" else Who.CHIEF to "Chief"
            else if (c > at.start[0] || m > at.start[1]) {
                if (!open) { open = true; full.fresh(); for (q in ring) { who = check(q); if (who != null) break } }
                until = now + at.after
            }
        }
        // step 3: the full check, until a little after the last sign of a name
        if (open && who == null) who = check(chunk)
        if (who == null && now >= blocked) who = agreed()
        if (who != null) { open = false; said = null; blocked = now + 25 } else if (open && now > until) open = false

        ring.addLast(chunk)
        while (ring.size > 20) ring.removeFirst()
        return finish(who)
    }

    private fun top(chunk: ShortArray): FloatArray {
        val t = floatArrayOf(-99f, -99f)
        ear.feed(chunk) { c, m -> if (c > t[0]) t[0] = c; if (m > t[1]) t[1] = m }
        return t
    }

    /**
     * The full check has a name: it counts if the tiny listener thought of the same one. That one may need a moment
     * longer to be sure, so the name is kept for half a second.
     */
    private fun check(chunk: ShortArray): Pair<Who, String>? {
        checked++
        full.feed(chunk)?.let { said = it; saidAt = now }
        return agreed()
    }

    private fun agreed(): Pair<Who, String>? {
        val w = said?.takeIf { now - saidAt <= 5 } ?: return null
        val i = if (w.first == Who.CORTANA) 0 else 1
        return w.takeIf { scores.any { it[i] > at.agree[i] } }
    }

    /** With the voice check on, the name is let finish first, and a bare "Chief" the phrase, so there is a voice to compare. */
    private fun finish(who: Pair<Who, String>?): Hit? {
        if (!locked) return who?.let { Hit(it.first, it.second, null) }
        if (waiting == null) { waiting = who ?: return null; waited = 0 }
        val w = waiting!!
        val done = if (w.first == Who.CORTANA) waited >= 3 else pause >= 4 || waited >= 15
        if (!done) { waited++; return null }
        val clip = ShortArray(phrase.sumOf { it.size })
        var o = 0
        phrase.forEach { it.copyInto(clip, o); o += it.size }
        phrase.clear(); waiting = null
        return Hit(w.first, w.second, clip)
    }

    private companion object {
        val NONE = floatArrayOf(-99f, -99f)
    }
}
