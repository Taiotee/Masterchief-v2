package com.masterchief.v2.conversation

import com.masterchief.v2.ai.AiRouter
import com.masterchief.v2.ai.ChatMessage
import com.masterchief.v2.ai.Personas
import com.masterchief.v2.ai.PhoneTools
import com.masterchief.v2.ai.Role
import com.masterchief.v2.ai.ToolExecutor
import com.masterchief.v2.ai.ToolSpec
import com.masterchief.v2.sound.Sfx
import com.masterchief.v2.sound.SoundFx
import com.masterchief.v2.ui.components.HoloState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class Persona { CORTANA, CHIEF }

data class ChatUi(
    val messages: List<ChatMessage> = emptyList(),
    val busy: Boolean = false,
    val holo: HoloState = HoloState.IDLE,
)

/**
 * The shared conversation with Cortana and Master Chief. The chat screens, the
 * floating icons and the wake word all talk through this, so a voice exchange
 * started from another app also shows up in the chat.
 */
class Conversation(
    private val router: AiRouter,
    private val sounds: SoundFx,
    private val speaker: suspend (Persona, String) -> Unit,
    private val speakReplies: suspend () -> Boolean,
    private val tools: (() -> Pair<List<ToolSpec>, ToolExecutor>)? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val flows = Persona.entries.associateWith { MutableStateFlow(ChatUi()) }

    fun state(p: Persona): StateFlow<ChatUi> = flows.getValue(p).asStateFlow()

    fun setHolo(p: Persona, h: HoloState) = flows.getValue(p).update { it.copy(holo = h) }

    fun clear(p: Persona) = flows.getValue(p).update { ChatUi() }

    /** Adds a status line from the system (e.g. "Sent to Ada on WhatsApp.") to a chat. */
    fun note(p: Persona, text: String) = flows.getValue(p).update {
        it.copy(messages = it.messages + ChatMessage(false, text, NOTE))
    }

    /** Sends from the chat screen (fire and forget). */
    fun send(p: Persona, text: String) {
        scope.launch { ask(p, text, speak = null) }
    }

    /**
     * Sends a message and waits for the reply. [speak]: true = always speak the reply,
     * false = never (the caller speaks it), null = follow the "Speak replies" setting.
     * Returns the reply text, or the error message.
     */
    suspend fun ask(p: Persona, text: String, speak: Boolean?): String {
        val clean = text.trim()
        val f = flows.getValue(p)
        if (clean.isEmpty() || f.value.busy) return ""
        f.update { it.copy(messages = it.messages + ChatMessage(true, clean), busy = true, holo = HoloState.THINKING) }
        sounds.play(Sfx.SEND)
        val history = f.value.messages.filter { it.meta != ERROR && it.meta != NOTE }.takeLast(24)
        val used = linkedSetOf<String>()
        com.masterchief.v2.docs.ShownPhotos.take()
        val kit = tools?.invoke()?.let { (specs, exec) ->
            AiRouter.ToolKit(specs, exec) { name -> used += PhoneTools.labelFor(name) }
        }
        return try {
            val reply = if (p == Persona.CORTANA) {
                router.chat(Role.CORTANA, Personas.cortana(), history, kit)
            } else {
                router.chat(Role.CHIEF, Personas.chief(), history, kit)
            }
            val tag = reply.model.label + (if (reply.usedBackup) " · backup" else "") +
                (if (used.isNotEmpty()) " · checked " + used.joinToString(", ") else "")
            val photos = com.masterchief.v2.docs.ShownPhotos.take()
            f.update { it.copy(messages = it.messages + ChatMessage(false, reply.text, tag, photos), busy = false, holo = HoloState.SPEAKING) }
            sounds.play(if (p == Persona.CORTANA) Sfx.REPLY else Sfx.CHIEF)
            when {
                speak == true || (speak == null && speakReplies()) -> speaker(p, reply.text)
                speak == null -> delay(2200)
                else -> Unit
            }
            f.update { if (it.holo == HoloState.SPEAKING) it.copy(holo = HoloState.IDLE) else it }
            reply.text
        } catch (e: Exception) {
            val msg = e.message ?: "Something went wrong"
            f.update { it.copy(messages = it.messages + ChatMessage(false, msg, ERROR), busy = false, holo = HoloState.IDLE) }
            sounds.play(Sfx.ERROR)
            msg
        }
    }

    companion object {
        const val ERROR = "error"
        const val NOTE = "status"
    }
}
