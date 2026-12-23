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
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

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
    fun send(p: Persona, text: String, byUser: Boolean = false) {
        scope.launch { ask(p, text, speak = null, byUser = byUser) }
    }

    /**
     * Sends a message and waits for the reply. [speak]: true = always speak the reply,
     * false = never (the caller speaks it), null = follow the "Speak replies" setting.
     * [byUser]: the user typed or said exactly this. Only then can it approve a skill; anything prepared by the app,
     * another app or a notification can't.
     * Returns the reply text, or the error message.
     */
    suspend fun ask(p: Persona, text: String, speak: Boolean?, byUser: Boolean = false): String {
        val clean = text.trim()
        val f = flows.getValue(p)
        if (clean.isEmpty() || f.value.busy) return ""
        val (reply, ok) = approval(p, clean, byUser)?.let { it to true } ?: answer(p, clean, null)
        if (!ok) return reply
        when {
            speak == true || (speak == null && speakReplies()) -> speaker(p, reply)
            speak == null -> delay(2200)
            else -> Unit
        }
        f.update { if (it.holo == HoloState.SPEAKING) it.copy(holo = HoloState.IDLE) else it }
        return reply
    }

    /** One job at a time: they share the screen. */
    private val orders = Mutex()

    /**
     * An order spoken in a live conversation. It goes to the operator's own model (AI Core → Master Chief) with all
     * the phone tools, exactly like a typed message. [said] is what the user said; [understood] is how the live voice
     * took it (for words the transcript got wrong). It keeps running if the call drops. Returns the report.
     */
    fun order(p: Persona, said: String, understood: String): Deferred<String> = scope.async {
        orders.withLock {
            withTimeoutOrNull(120_000) { flows.getValue(p).first { !it.busy } }
            val heard = said.trim()
            // no transcript: only Gemini's rewording, which is good enough for an order but not for an approval
            if (heard.isBlank()) com.masterchief.v2.skills.SkillApproval.unheard(understood)?.let { return@withLock it }
            approval(p, heard, byUser = heard.isNotBlank()) ?: answer(p, heard.ifBlank { understood.trim() }, understood.trim()).first
        }
    }

    /** A scheduled job: waits its turn, then runs like a typed message. Second = the model answered. */
    suspend fun job(p: Persona, text: String): Pair<String, Boolean> = kotlinx.coroutines.withContext(Dispatchers.Main) {
        orders.withLock {
            if (withTimeoutOrNull(4 * 60_000L) { flows.getValue(p).first { !it.busy } } == null) "I was busy with something else the whole time." to false
            else answer(p, text, null).also { flows.getValue(p).update { it.copy(holo = HoloState.IDLE) } }
        }
    }

    /** The user's own words approving a skill are dealt with here, by Spartan, before any AI sees them. */
    private fun approval(p: Persona, text: String, byUser: Boolean): String? {
        if (!byUser) return null
        val last = flows.getValue(p).value.messages.lastOrNull { !it.fromUser && it.meta != NOTE && it.meta != ERROR }?.text.orEmpty()
        val reply = com.masterchief.v2.skills.SkillApproval.handle(appContext, text, last) ?: return null
        val add = listOf(ChatMessage(true, text), ChatMessage(false, reply, "Spartan OS · skill approval"))
        flows.getValue(p).update { it.copy(messages = it.messages + add) }
        add.forEach { persist(p, it) }
        return reply
    }

    /** Puts [text] in the chat, has the right model answer it (and act), and adds the answer. Second = it worked. */
    private suspend fun answer(p: Persona, text: String, understood: String?): Pair<String, Boolean> {
        val spoken = understood != null
        val f = flows.getValue(p)
        f.update { it.copy(messages = it.messages + ChatMessage(true, text), busy = true, holo = if (spoken) it.holo else HoloState.THINKING) }
        persist(p, ChatMessage(true, text))
        sounds.play(Sfx.SEND)
        val history = f.value.messages.filter { it.meta != ERROR && it.meta != NOTE }.takeLast(24)
            // the live voice's own "I can't do that" or "done" must not talk the operator out of doing it
            .filterNot { spoken && !it.fromUser && it.meta == LIVE && com.masterchief.v2.voice.Orders.isEmptyTalk(it.text) }
        val used = linkedSetOf<String>()
        com.masterchief.v2.screen.Mission.begin()
        com.masterchief.v2.docs.ShownPhotos.take()
        com.masterchief.v2.ui.screens.SettingsJump.take()
        com.masterchief.v2.ai.SettingsControl.take()
        val kit = tools?.invoke()?.let { (specs, exec) ->
            val run: ToolExecutor = if (!spoken) exec else { name, args ->
                if (com.masterchief.v2.screen.Mission.stopped) com.masterchief.v2.screen.SendFlow.STOPPED else exec(name, args)
            }
            AiRouter.ToolKit(specs, run) { name ->
                used += PhoneTools.labelFor(name)
                sounds.play(Sfx.SCAN, 0.3f)
            }
        }
        return try {
            val memory = kotlinx.coroutines.withContext(Dispatchers.IO) { runCatching { MemoryStore.contextFor(appContext, text) }.getOrDefault("") } +
                runCatching { com.masterchief.v2.skills.Skills.context(appContext) }.getOrDefault("")
            val reply = when {
                understood != null -> router.chat(Role.CHIEF, Personas.chief(memory) + Personas.spokenOrder(p, understood), history, kit)
                p == Persona.CORTANA -> router.chat(Role.CORTANA, Personas.cortana(memory), history, kit)
                else -> router.chat(Role.CHIEF, Personas.chief(memory), history, kit)
            }
            val tag = reply.model.label + (if (reply.usedBackup) " · backup" else "") + (if (spoken) " · voice order" else "") +
                (if (used.isNotEmpty()) " · checked " + used.joinToString(", ") else "")
            val photos = com.masterchief.v2.docs.ShownPhotos.take()
            val setting = com.masterchief.v2.ui.screens.SettingsJump.take()
            // a skill was drafted: Spartan reads out what was really saved, and asks for the user's approval
            val text2 = listOf(reply.text, com.masterchief.v2.skills.SkillApproval.takeReadBack(appContext)).filter { it.isNotBlank() }.joinToString("\n\n")
            val answer = ChatMessage(false, text2, tag, photos, setting?.name, com.masterchief.v2.ai.SettingsControl.take())
            f.update { it.copy(messages = it.messages + answer, busy = false, holo = if (spoken) it.holo else HoloState.SPEAKING) }
            persist(p, answer)
            com.masterchief.v2.screen.Mission.end(reply.text)
            Learner.learn(appContext, text, reply.text)
            runCatching { com.masterchief.v2.extras.Medals.add(appContext, "first_contact"); com.masterchief.v2.extras.Medals.add(appContext, "hundred") }
            if (!spoken) sounds.play(if (p == Persona.CORTANA) Sfx.REPLY else Sfx.CHIEF)
            text2 to true
        } catch (e: kotlinx.coroutines.CancellationException) {
            f.update { it.copy(messages = it.messages + ChatMessage(false, "Stopped before it finished.", ERROR), busy = false, holo = HoloState.IDLE) }
            com.masterchief.v2.screen.Mission.end("Stopped before it finished.")
            throw e
        } catch (e: Exception) {
            val msg = e.message ?: "Something went wrong"
            f.update { it.copy(messages = it.messages + ChatMessage(false, msg, ERROR), busy = false, holo = if (spoken) it.holo else HoloState.IDLE) }
            com.masterchief.v2.screen.Mission.end("⚠ $msg")
            sounds.play(Sfx.ERROR)
            msg to false
        }
    }

    companion object {
        const val ERROR = "error"
        const val NOTE = "status"
        /** Tag on answers the live voice gave itself. */
        const val LIVE = "Gemini Live"
    }
}
