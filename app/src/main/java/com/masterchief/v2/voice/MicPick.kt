package com.masterchief.v2.voice

/** Which Bluetooth mic to use. No Android code, so MicPickTest checks it on every build. */
internal object MicPick {
    data class Dev(val id: Int, val name: String)

    /**
     * [choice]: "phone", "bluetooth" or "auto". [mics]: connected Bluetooth devices with a microphone. [music]: names of
     * the Bluetooth devices that play music, because earbuds do and a smartwatch usually doesn't.
     */
    fun pick(choice: String, mics: List<Dev>, music: Set<String>): Dev? =
        if (choice == "phone") null else mics.firstOrNull { it.name in music } ?: mics.firstOrNull()

    fun parse(v: String): String? = when (v.trim().lowercase()) {
        "phone", "built-in", "built in", "phone mic", "phone's mic" -> "phone"
        "bluetooth", "earbuds", "earphones", "headset", "headphones", "airpods" -> "bluetooth"
        "auto", "automatic" -> "auto"
        else -> null
    }
}
