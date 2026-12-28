package com.masterchief.v2.voice

import com.masterchief.v2.SpartanApp
import com.masterchief.v2.conversation.Persona
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Who is speaking out loud right now, with the standard voice or in a live conversation, and one way to silence both. */
object Talking {
    private val _who = MutableStateFlow<Persona?>(null)
    val who: StateFlow<Persona?> = _who.asStateFlow()
    private var standard: Persona? = null
    private var live: Persona? = null

    @Synchronized fun standard(p: Persona?) { standard = p; _who.value = live ?: standard }
    @Synchronized fun live(p: Persona?) { if (live != p) { live = p; _who.value = live ?: standard } }

    /** Stops the voice at once, also what was waiting to be said. Tasks carry on, and so does the conversation. */
    fun hush() {
        LiveTalk.hush()
        SpartanApp.instance.voice.hush()
        synchronized(this) { standard = null; live = null; _who.value = null }
    }
}
