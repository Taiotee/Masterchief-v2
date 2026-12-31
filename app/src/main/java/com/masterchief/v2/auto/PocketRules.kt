package com.masterchief.v2.auto

import kotlin.math.abs

/** Is the phone in a pocket or bag, and may Spartan speak up there? No Android code, so PocketRulesTest checks it on every build. */
internal object PocketRules {
    /** What the sensors say; null = that one gave no answer. [z]: how the screen faces, 9.8 = up, -9.8 = down. */
    data class Reading(val screenOn: Boolean, val near: Boolean?, val lux: Float?, val z: Float?, val moving: Boolean)

    fun inPocket(r: Reading): Boolean {
        if (r.screenOn) return false                       // being looked at
        val dark = r.lux == null || r.lux < 15f
        val faceDown = r.z != null && r.z < -8f
        // something against the screen, and dark: a pocket, a bag, or lying still on its face on a table
        if (r.near == true) return dark && !(faceDown && !r.moving)
        // some phones only use that sensor during calls: pitch dark and not lying flat will do
        return r.lux != null && r.lux < 3f && r.z != null && abs(r.z) < 8f
    }

    /** Lying flat and still, as on a bedside table in the dark. */
    fun lyingStill(r: Reading) = r.z != null && abs(r.z) > 8.5f && !r.moving

    enum class How { SPEAK, VIBRATE }

    /** How to tell something nobody asked for. Driving: the user switched on reading aloud for exactly that. */
    fun how(on: Boolean, pocket: Boolean, earbuds: Boolean, driving: Boolean) =
        if (on && pocket && !earbuds && !driving) How.VIBRATE else How.SPEAK

    /** What there is to tell. REMINDER: an ordinary one, and other things that can wait. NUDGE: Cortana's own ideas. */
    enum class Weight { URGENT, PARKING, TIMER, REMINDER, NUDGE }
    /** [buzz]: what it should feel like; null = nothing. [again]: it can only be felt, so it buzzes again until it's dealt with. */
    data class Plan(val speak: Boolean, val buzz: Buzzes.Kind?, val again: Boolean = false)

    /**
     * How to tell something nobody asked for just now. [how]: what the pocket allows. [silent]: the phone is on silent or vibrate.
     * [mute]: the media volume is at zero, so speaking would reach nobody.
     */
    fun plan(what: Weight, how: How, silent: Boolean, dnd: Boolean, mute: Boolean, earbuds: Boolean, driving: Boolean): Plan {
        val quiet = (silent || dnd) && !driving
        val strong = what == Weight.URGENT || what == Weight.PARKING || what == Weight.TIMER
        val speak = !mute && how == How.SPEAK && (!quiet || (earbuds && (!dnd || strong)))
        val buzz = when {
            what == Weight.URGENT -> Buzzes.Kind.URGENT
            speak -> null
            strong -> if (what == Weight.PARKING) Buzzes.Kind.PARKING else Buzzes.Kind.URGENT
            quiet && (dnd || what == Weight.NUDGE) -> null
            else -> Buzzes.Kind.REMINDER
        }
        return Plan(speak, buzz, again = strong && !speak && (quiet || mute))
    }

    private val OTHERS_HEAR = Regex("speaker|sound ?bar|boom|\\b(?:tv|car|home|echo|nest|flip|charge|partybox|megaboom|xtreme)\\b|car ?play|carkit", RegexOption.IGNORE_CASE)
    /** A Bluetooth speaker or car isn't an ear. */
    fun isEarbud(name: String) = !OTHERS_HEAR.containsMatchIn(name)
}
