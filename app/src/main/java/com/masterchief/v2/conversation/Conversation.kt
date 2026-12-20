package com.masterchief.v2.conversation

import com.masterchief.v2.ai.AiRouter
import com.masterchief.v2.ai.ChatMessage
import com.masterchief.v2.ai.Personas
import com.masterchief.v2.ai.PhoneTools
import com.masterchief.v2.ai.Role
import com.masterchief.v2.ai.ToolExecutor
import com.masterchief.v2.ai.ToolSpec
import com.masterchief.v2.memory.Learner
import com.masterchief.v2.memory.MemoryStore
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
    private val appContext: android.content.Context,
    private val router: AiRouter,
    private val sounds: SoundFx,
    private val speaker: suspend (Persona, String) -> Unit,
    private val speakReplies: suspend () -> Boolean,
    private val tools: (() -> Pair<List<ToolSpec>, ToolExecutor>)? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val flows = Persona.entries.associateWith { MutableStateFlow(ChatUi()) }

    init {
        // Bring back the recent conversation from long-term memory.
        scope.launch {
            Persona.entries.forEach { p ->
                val past = kotlinx.coroutines.withContext(Dispatchers.IO) { MemoryStore.recentMessages(appContext, p.name, 40) }
                if (past.isNotEmpty()) flows.getValue(p).update { if (it.messages.isEmpty()) it.copy(messages = past) else it }
            }
        }
    }

    private fun persist(p: Persona, m: ChatMessage) {
        scope.launch(Dispatchers.IO) { MemoryStore.saveMessage(appContext, p.name, m) }
    }

    fun state(p: Persona): StateFlow<ChatUi> = flows.getValue(p).asStateFlow()

    fun setHolo(p: Persona, h: HoloState) = flows.getValue(p).update { it.copy(holo = h) }

    fun clear(p: Persona) = flows.getValue(p).update { ChatUi() }

    /** Adds a status line from the system (e.g. "Sent to Ada on WhatsApp.") to a chat. */
    fun note(p: Persona, text: String) {
        val m = ChatMessage(false, text, NOTE)
        flows.getValue(p).update { it.copy(messages = it.messages + m) }
        persist(p, m)
    }

    /** The recent messages (no errors or status lines), oldest first. */
    fun recent(p: Persona, n: Int): List<ChatMessage> =
        flows.getValue(p).value.messages.filter { it.meta != ERROR && it.meta != NOTE }.takeLast(n)

    /** The phone tools and their executor, for live voice mode. */
    fun toolKit(): Pair<List<ToolSpec>, ToolExecutor>? = tools?.invoke()

    /** A finished exchange from live voice mode (it was already answered out loud): adds it to the chat and memory. */
    fun record(p: Persona, user: String, reply: String, tag: String) {
        val add = buildList {
            if (user.isNotBlank()) add(ChatMessage(true, user))
            if (reply.isNotBlank()) add(ChatMessage(false, reply, tag))
        }
        if (add.isEmpty()) return
        flows.getValue(p).update { it.copy(messages = it.messages + add) }
        add.forEach { persist(p, it) }
        if (user.isNotBlank() && reply.isNotBlank()) scope.launch { runCatching { Learner.learn(appContext, user, reply) } }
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
        persist(p, ChatMessage(true, clean))
        sounds.play(Sfx.SEND)
        val history = f.value.messages.filter { it.meta != ERROR && it.meta != NOTE }.takeLast(24)
        val used = linkedSetOf<String>()
        com.masterchief.v2.screen.Mission.begin()
        com.masterchief.v2.docs.ShownPhotos.take()
        com.masterchief.v2.ui.screens.SettingsJump.take()
        com.masterchief.v2.ai.SettingsControl.take()
        val kit = tools?.invoke()?.let { (specs, exec) ->
            AiRouter.ToolKit(specs, exec) { name ->
                used += PhoneTools.labelFor(name)
                sounds.play(Sfx.SCAN, 0.3f)
            }
        }
        return try {
            val memory = kotlinx.coroutines.withContext(Dispatchers.IO) { runCatching { MemoryStore.contextFor(appContext, clean) }.getOrDefault("") } +
                runCatching { com.masterchief.v2.skills.Skills.context(appContext) }.getOrDefault("")
            val reply = if (p == Persona.CORTANA) {
                router.chat(Role.CORTANA, Personas.cortana(memory), history, kit)
            } else {
                router.chat(Role.CHIEF, Personas.chief(memory), history, kit)
            }
            val tag = reply.model.label + (if (reply.usedBackup) " · backup" else "") +
                (if (used.isNotEmpty()) " · checked " + used.joinToString(", ") else "")
            val photos = com.masterchief.v2.docs.ShownPhotos.take()
            val setting = com.masterchief.v2.ui.screens.SettingsJump.take()
            val answer = ChatMessage(false, reply.text, tag, photos, setting?.name, com.masterchief.v2.ai.SettingsControl.take())
            f.update { it.copy(messages = it.messages + answer, busy = false, holo = HoloState.SPEAKING) }
            persist(p, answer)
            com.masterchief.v2.screen.Mission.end(reply.text)
            Learner.learn(appContext, clean, reply.text)
            runCatching { com.masterchief.v2.extras.Medals.add(appContext, "first_contact"); com.masterchief.v2.extras.Medals.add(appContext, "hundred") }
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
            com.masterchief.v2.screen.Mission.end("⚠ $msg")
            sounds.play(Sfx.ERROR)
            msg
        }
    }

    companion object {
        const val ERROR = "error"
        const val NOTE = "status"
    }
}
