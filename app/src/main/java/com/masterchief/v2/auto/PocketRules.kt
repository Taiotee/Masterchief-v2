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

    private val OTHERS_HEAR = Regex("speaker|sound ?bar|boom|\\b(?:tv|car|home|echo|nest|flip|charge|partybox|megaboom|xtreme)\\b|car ?play|carkit", RegexOption.IGNORE_CASE)
    /** A Bluetooth speaker or car isn't an ear. */
    fun isEarbud(name: String) = !OTHERS_HEAR.containsMatchIn(name)
}
