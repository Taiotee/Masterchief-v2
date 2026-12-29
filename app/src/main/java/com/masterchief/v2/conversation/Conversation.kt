package com.masterchief.v2.conversation

import com.masterchief.v2.ai.AiRouter
import com.masterchief.v2.ai.ChatMessage
import com.masterchief.v2.ai.JobControl
import com.masterchief.v2.ai.NoConnection
import com.masterchief.v2.ai.Personas
import com.masterchief.v2.ai.PhoneTools
import com.masterchief.v2.ai.Role
import com.masterchief.v2.ai.StoppedByUser
import com.masterchief.v2.ai.ToolExecutor
import com.masterchief.v2.ai.ToolSpec
import com.masterchief.v2.local.LearnRules
import com.masterchief.v2.local.Learned
import com.masterchief.v2.local.Offline
import com.masterchief.v2.local.Talk
import com.masterchief.v2.local.TalkRules
import com.masterchief.v2.memory.Learner
import com.masterchief.v2.memory.MemoryStore
import com.masterchief.v2.messages.MessageGate
import com.masterchief.v2.net.NetHealth
import com.masterchief.v2.net.NetRules
import com.masterchief.v2.screen.Mission
import com.masterchief.v2.sound.Sfx
import com.masterchief.v2.sound.SoundFx
import com.masterchief.v2.ui.components.HoloState
import com.masterchief.v2.voice.Orders
import kotlinx.coroutines.CompletableDeferred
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
    private val flows = Persona.entries.associateWith { MutableStateFlow(ChatUi()) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main + com.masterchief.v2.update.CrashWatch.guard {
        flows.values.forEach { f -> f.update { it.copy(busy = false, holo = HoloState.IDLE) } }
    })

    init {
        // Bring back the recent conversation from long-term memory.
        scope.launch {
            Persona.entries.forEach { p ->
                bringBack(p)
            }
        }
    }

    /** Puts the saved messages back above whatever is in the chat now. False if there are none. */
    suspend fun bringBack(p: Persona): Boolean {
        val past = kotlinx.coroutines.withContext(Dispatchers.IO) { MemoryStore.recentMessages(appContext, p.name, 40) }
        if (past.isEmpty()) return false
        flows.getValue(p).update { ui ->
            val first = ui.messages.firstOrNull()?.time ?: Long.MAX_VALUE
            ui.copy(messages = past.filter { it.time < first } + ui.messages)
        }
        return true
    }

    /** Is there anything saved to bring back? */
    suspend fun hasPast(p: Persona): Boolean = kotlinx.coroutines.withContext(Dispatchers.IO) { MemoryStore.recentMessages(appContext, p.name, 1).isNotEmpty() }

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

    /** What was recently said in the chat with the other one and looked up on the Web page, for [p]'s instructions; "" when sharing is off. */
    fun shared(p: Persona): String {
        if (!sharing(appContext)) return ""
        val other = if (p == Persona.CORTANA) Persona.CHIEF else Persona.CORTANA
        val lines = English.tidy(flows.getValue(other).value.messages.takeLast(40), { it.fromUser || it.meta == NOTE }, { it.text })
            // the live voice's own "done" or "I can't" is not what happened
            .filterNot { !it.fromUser && it.meta == LIVE && Orders.isEmptyTalk(it.text) }
            .map { SharedChat.Line(it.fromUser, it.text, it.time, when (it.meta) { ERROR -> SharedChat.Kind.FAILED; NOTE -> SharedChat.Kind.STATUS; else -> SharedChat.Kind.TALK }) }
        return SharedChat.block(lines, if (other == Persona.CORTANA) "Cortana" else "Master Chief", System.currentTimeMillis()) + com.masterchief.v2.web.WebAsk.recent()
    }

    /** A finished exchange from live voice mode (it was already answered out loud): adds it to the chat and memory. */
    fun record(p: Persona, user: String, reply: String, tag: String) {
        val add = buildList {
            if (user.isNotBlank()) add(ChatMessage(true, user))
            if (reply.isNotBlank()) add(ChatMessage(false, reply, tag))
        }
        if (add.isEmpty()) return
        if (p == Persona.CORTANA && user.isNotBlank()) com.masterchief.v2.memory.Care.heard(appContext, recent(p, 1).lastOrNull())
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
     * [sure]: false if it was spoken and may not have been the user: it can ask, but not approve.
     * Returns the reply text, or the error message.
     */
    suspend fun ask(p: Persona, text: String, speak: Boolean?, byUser: Boolean = false, sure: Boolean = true): String {
        val clean = text.trim()
        val f = flows.getValue(p)
        if (byUser && Orders.isStop(clean) && working()) {
            Mission.stop()
            say(p, clean, STOPPED)
            return STOPPED
        }
        if (clean.isEmpty() || f.value.busy) return ""
        if (byUser && p == Persona.CORTANA) com.masterchief.v2.memory.Care.heard(appContext, recent(p, 1).lastOrNull())
        val own = own(p, clean, byUser, sure) ?: if (byUser && !NetHealth.online(appContext) && noAi(p)) Own(talk(p, clean) ?: Offline.refuse(clean).also { say(p, clean, it) }) else null
        val (reply, ok) = own?.reply?.let { r -> Outcome(own?.then?.let { "$r " + carryOn(p, it, null).text } ?: r, true) }
            ?: answer(p, own?.instead ?: clean, null, teach = byUser && own == null)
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

    private class Waiting(var text: String) {
        val since = System.currentTimeMillis()
        val stops = Mission.stops
        /** Stop was pressed after this order was given. */
        val calledOff get() = Mission.stops != stops
    }

    /** Orders given and not finished: the one running and those behind it. */
    private val queue = java.util.concurrent.CopyOnWriteArrayList<Waiting>()
    /** Orders that were given up because they couldn't start in time, and when. */
    private val missed = java.util.concurrent.CopyOnWriteArrayList<Pair<String, Long>>()
    /** Spartan's last "Do you still want them?". */
    @Volatile private var asked = ""
    /** When the connection last let a job down. */
    @Volatile private var troubleAt = 0L

    private fun working() = queue.isNotEmpty() || Mission.active || flows.values.any { it.value.busy }

    /** No internet, and not a command: a conversation with the AI on this phone. Null when it isn't there or the words are no more than a noise. */
    private suspend fun talk(p: Persona, said: String): String? {
        if (!Offline.on(appContext) || !Talk.ready(appContext) || !Talk.supported() || !TalkRules.worth(said)) return null
        val f = flows.getValue(p)
        val before = f.value.messages.filter { it.meta != ERROR && it.meta != NOTE && System.currentTimeMillis() - it.time < 30 * 60_000L }.map { it.fromUser to it.text }
        val question = ChatMessage(true, said)
        f.update { it.copy(messages = it.messages + question, busy = true, holo = HoloState.THINKING) }
        persist(p, question)
        val control = JobControl()
        Mission.begin(control)
        val answer = try {
            val r = kotlinx.coroutines.withContext(control) { JobControl.guard(step = false, host = "") { Talk.ask(appContext, p == Persona.CHIEF, before, said) } }
            ChatMessage(false, r?.text ?: "I can't do that without the internet.", if (r?.ok == true) OFFLINE else SPARTAN)
        } catch (e: kotlinx.coroutines.CancellationException) {
            f.update { it.copy(busy = false, holo = HoloState.IDLE) }
            throw e
        } catch (e: StoppedByUser) {
            ChatMessage(false, STOPPED, SPARTAN)
        } catch (e: Exception) {
            ChatMessage(false, "My offline AI ran into a problem: ${e.message ?: "unknown"}.", SPARTAN)
        } finally {
            Mission.finished(control)
        }
        f.update { it.copy(messages = it.messages + answer, busy = false, holo = HoloState.IDLE) }
        persist(p, answer)
        return answer.text
    }

    /** Adds a finished exchange that Spartan dealt with itself. */
    private fun say(p: Persona, said: String, reply: String, tag: String = SPARTAN) {
        val add = listOfNotNull(said.takeIf { it.isNotBlank() }?.let { ChatMessage(true, it) }, ChatMessage(false, reply, tag))
        flows.getValue(p).update { it.copy(messages = it.messages + add) }
        add.forEach { persist(p, it) }
    }

    /**
     * An order spoken in a live conversation. It goes to the operator's own model (AI Core → Master Chief) with all
     * the phone tools, exactly like a typed message. [said] is what the user said; [understood] is how the live voice
     * took it (for words the transcript got wrong). It keeps running if the call drops. Returns the report, or "" when
     * there's nothing to say (it was called off, or the report of a later order covers it).
     *
     * An order is wanted now: one that can't start soon is dropped and the user asked, never run later by surprise.
     */
    fun order(p: Persona, said: String, understood: String, sure: Boolean = true): Deferred<String> {
        val item = Waiting(said.ifBlank { understood }.trim())
        if (Orders.isStop(item.text) && working()) {
            Mission.stop()
            say(p, item.text, STOPPED)
            return CompletableDeferred(STOPPED)
        }
        if (queue.any { !it.calledOff && OrderQueue.repeats(it.text, item.text) }) return CompletableDeferred("I'm still on that one.")
        queue += item
        return scope.async {
            try {
                orders.withLock { runOrder(p, item, said.trim(), understood.trim(), sure) }
            } finally {
                queue -= item
                if (queue.isEmpty()) askMissed()
            }
        }
    }

    private suspend fun runOrder(p: Persona, item: Waiting, heard: String, understood: String, sure: Boolean): String {
        if (item.calledOff) return ""
        val free = withTimeoutOrNull(OrderQueue.MOST_MS) { flows.getValue(p).first { !it.busy } } != null
        if (item.calledOff) return ""
        if (!free || !OrderQueue.stillWanted(System.currentTimeMillis() - item.since, troubleAt > item.since)) return giveUp(p, item, offline = !online())
        // no transcript: only Gemini's rewording, which is good enough for an order but not for an approval
        if (heard.isBlank()) (MessageGate.unheard(understood)?.also { say(p, "", it) } ?: com.masterchief.v2.skills.SkillApproval.unheard(understood))?.let { return it }
        val own = own(p, heard, byUser = heard.isNotBlank(), sure)
        own?.reply?.let { r -> return own?.then?.let { "$r " + carryOn(p, it, "").text } ?: r }
        own?.instead?.let { item.text = it }
        if (!online()) return giveUp(p, item, offline = true)
        val out = answer(p, own?.instead ?: heard.ifBlank { understood }, if (own == null) understood else "", teach = own == null && heard.isNotBlank())
        // the connection let it down before it did anything: nothing is half done, so it can simply be offered again
        if (out.neverStarted && !item.calledOff) return giveUp(p, item, offline = !online(), shown = true)
        return out.text
    }

    /** Drops an order that couldn't start in time, and says so (once, for all of them). */
    private suspend fun giveUp(p: Persona, item: Waiting, offline: Boolean, shown: Boolean = false): String {
        missed += item.text to System.currentTimeMillis()
        if (!shown) say(p, item.text, "Not done: I couldn't start this in time.", ERROR)
        if (queue.any { it !== item && !it.calledOff }) return ""       // the last one waiting speaks for all of them
        val list = stillMissed()
        val text = listOf(if (offline) "" else NetHealth.blame(), OrderQueue.report(list, offline)).filter { it.isNotBlank() }.joinToString(" ")
        if (offline) whenOnline() else asked = text
        say(p, "", text)
        return text
    }

    private fun stillMissed(): List<String> {
        missed.removeAll { System.currentTimeMillis() - it.second > OrderQueue.KEEP_MS }
        if (missed.isEmpty()) asked = ""
        return missed.map { it.first }.distinct()
    }

    /** Orders were dropped and haven't been asked about yet: asks once, in the chat and as a notification. */
    private fun askMissed() {
        val list = stillMissed()
        if (list.isEmpty() || asked.isNotEmpty()) return
        if (!online()) { whenOnline(); return }
        asked = OrderQueue.backOnline(list)
        say(Persona.CORTANA, "", asked)
        MissedNotice.show(appContext, asked)
    }

    private fun online(): Boolean = !needsNet || MissedNotice.online(appContext)
    private fun whenOnline() = MissedNotice.whenOnline(appContext) { scope.launch { asked = ""; askMissed() } }
    @Volatile private var needsNet = true

    /** The user answered "Do you still want them?" on the notification. */
    fun missedChoice(yes: Boolean) {
        val list = stillMissed()
        missed.clear(); asked = ""
        MissedNotice.clear(appContext)
        if (yes && list.isNotEmpty()) order(Persona.CHIEF, OrderQueue.redo(list), "")
    }

    /** A scheduled job: waits its turn, then runs like a typed message. Second = the model answered. */
    suspend fun job(p: Persona, text: String): Pair<String, Boolean> = kotlinx.coroutines.withContext(Dispatchers.Main) {
        val item = Waiting(text)
        orders.withLock {
            if (item.calledOff) return@withLock STOPPED to false
            if (withTimeoutOrNull(4 * 60_000L) { flows.getValue(p).first { !it.busy } } == null) "I was busy with something else the whole time." to false
            else if (item.calledOff) STOPPED to false
            else answer(p, text, null, alone = true).let { o -> MessageGate.notHeard(); flows.getValue(p).update { it.copy(holo = HoloState.IDLE) }; o.text to o.ok }
        }
    }

    /** What Spartan does with the user's words itself: [reply] answers them; [instead] is what to carry out in their place. */
    private class Own(val reply: String?, val instead: String? = null, val then: String? = null)

    /** The message in the middle of a request has gone: does the rest of it. */
    private suspend fun carryOn(p: Persona, then: String, understood: String?): Outcome = answer(p, "Carry on with the rest: $then", understood)

    /** A message was sent from its card or the panel over the app: notes it, and carries on with the rest of that request. */
    fun sentFromCard(id: Long, ok: Boolean, result: String) {
        note(Persona.CORTANA, (if (ok) "✓ " else "⚠ ") + result)
        val then = MessageGate.takeThen(id)
        if (ok && then != null) order(Persona.CHIEF, "Carry on with the rest: $then", "")
    }

    /** The user's own words answering Spartan itself (approving a skill, dropped orders) are dealt with here, before any AI sees them. */
    private suspend fun own(p: Persona, text: String, byUser: Boolean, sure: Boolean): Own? {
        if (!byUser) return null
        val last = flows.getValue(p).value.messages.lastOrNull { !it.fromUser && it.meta != NOTE && it.meta != ERROR }?.text.orEmpty()
        if (asked.isNotEmpty() && last == asked) when (OrderQueue.answer(text)) {
            true -> { val list = stillMissed(); missed.clear(); asked = ""; MissedNotice.clear(appContext); if (list.isNotEmpty()) return Own(null, OrderQueue.redo(list)) }
            false -> { missed.clear(); asked = ""; MissedNotice.clear(appContext); return "Okay, I've dropped it.".let { say(p, text, it); Own(it) } }
            null -> Unit
        }
        MessageGate.handle(appContext, text, last, sure)?.let { a ->
            say(p, text, a.reply)
            return Own(a.reply, then = a.then)
        }
        // answered here, because the AI can't be reached when it matters
        if (NetRules.asks(text)) return NetHealth.report(NetHealth.test()).let { say(p, text, it); Own(it) }
        val since = flows.getValue(p).value.messages.takeLastWhile { !it.fromUser }.filter { it.meta != NOTE && it.meta != ERROR }.map { it.text }
        com.masterchief.v2.skills.SkillApproval.handle(appContext, text, since, sure)?.let { reply ->
            say(p, text, reply, "Spartan OS · skill approval")
            return Own(reply)
        }
        // clear commands Spartan can carry out alone, and the only ones that work without the internet
        return Offline.handle(appContext, text, last, noAi(p))?.let { say(p, text, it); Own(it) }
    }

    /** The AI can't be reached: there's no internet, and it isn't one on the home network. */
    private suspend fun noAi(p: Persona) = Offline.noInternet(appContext) && router.needsInternet(if (p == Persona.CORTANA) Role.CORTANA else Role.CHIEF)

    /** How a request ended. [neverStarted]: the connection failed before anything was done. */
    private data class Outcome(val text: String, val ok: Boolean, val neverStarted: Boolean = false)

    /**
     * Puts [text] in the chat, has the right model answer it (and act), and adds the answer. Second = it worked.
     * [teach]: these are the user's own words, so Spartan may remember a simple action that worked.
     */
    private suspend fun answer(p: Persona, text: String, understood: String?, teach: Boolean = false, alone: Boolean = false): Outcome {
        val spoken = understood != null
        val control = JobControl(if (spoken) FIRST_ANSWER_MS else null)
        val f = flows.getValue(p)
        f.update { it.copy(messages = it.messages + ChatMessage(true, text), busy = true, holo = if (spoken) it.holo else HoloState.THINKING) }
        persist(p, ChatMessage(true, text))
        sounds.play(Sfx.SEND)
        val history = f.value.messages.filter { it.meta != ERROR && it.meta != NOTE }.takeLast(24)
            // the live voice's own "I can't do that" or "done" must not talk the operator out of doing it
            .filterNot { spoken && !it.fromUser && it.meta == LIVE && Orders.isEmptyTalk(it.text) }
            .let { English.tidy(it, { m -> m.fromUser || MessageGate.isReadOut(m.text) }, { m -> m.text }) }
        val used = linkedSetOf<String>()
        val calls = java.util.concurrent.CopyOnWriteArrayList<LearnRules.Call>()
        Mission.begin(control)
        MessageGate.begin()
        com.masterchief.v2.docs.ShownPhotos.take()
        com.masterchief.v2.ui.screens.SettingsJump.take()
        com.masterchief.v2.ai.SettingsControl.take()
        val kit = tools?.invoke()?.let { (specs, exec) ->
            val run: ToolExecutor = { name, args ->
                if (Mission.stopped) com.masterchief.v2.screen.SendFlow.STOPPED
                else (try { exec(name, args) } catch (e: Error) {     // out of memory, for one: this step fails, the app doesn't
                    com.masterchief.v2.update.CrashWatch.caught(e); "FAILED: that was too much for the phone (${e.javaClass.simpleName}). Tell the user it couldn't be done this way."
                }).also { r -> if (teach) calls += LearnRules.Call(name, args.mapValues { (it.value as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty() }, r.take(300)) }
            }
            AiRouter.ToolKit(specs, run) { name ->
                used += PhoneTools.labelFor(name)
                sounds.play(Sfx.SCAN, 0.3f)
            }
        }
        return try {
            val memory = kotlinx.coroutines.withContext(Dispatchers.IO) { runCatching { MemoryStore.contextFor(appContext, text) }.getOrDefault("") } +
                runCatching { com.masterchief.v2.skills.Skills.context(appContext) }.getOrDefault("") +
                (if (p == Persona.CORTANA && !alone) runCatching { com.masterchief.v2.memory.Care.context(appContext) }.getOrDefault("") else "")
            // what was just said to the other one; a scheduled job does only its own steps
            val shared = if (alone) "" else shared(p)
            needsNet = router.needsInternet(if (p == Persona.CORTANA && !spoken) Role.CORTANA else Role.CHIEF)
            val reply = kotlinx.coroutines.withContext(control) { when {
                understood != null -> router.chat(Role.CHIEF, Personas.chief(memory) + shared + Personas.spokenOrder(p, understood), history, kit)
                p == Persona.CORTANA -> router.chat(Role.CORTANA, Personas.cortana(memory) + shared, history, kit)
                else -> router.chat(Role.CHIEF, Personas.chief(memory) + shared, history, kit)
            }.let { r ->
                // it slipped into another language that nobody asked for: the same answer again, in English
                if (!English.foreign(r.text) || history.filter { it.fromUser }.takeLast(3).any { English.asked(it.text) }) r
                else try {
                    val again = router.chat(if (p == Persona.CORTANA && !spoken) Role.CORTANA else Role.CHIEF, English.TO_ENGLISH, listOf(ChatMessage(true, r.text))).text
                    if (again.isBlank() || English.foreign(again)) r else r.copy(text = again)
                } catch (e: com.masterchief.v2.ai.AiException) { r }
            } }
            val tag = reply.model.label + (if (reply.usedBackup) " · backup" else "") + (if (spoken) " · voice order" else "") +
                (if (used.isNotEmpty()) " · checked " + used.joinToString(", ") else "")
            val photos = com.masterchief.v2.docs.ShownPhotos.take()
            val setting = com.masterchief.v2.ui.screens.SettingsJump.take()
            // a skill was drafted: Spartan reads out what was really saved, and asks for the user's approval
            // a message was drafted: Spartan reads out exactly what would be sent, and takes the user's answer itself
            val readOut = MessageGate.takeReadOut()
            val text2 = listOf(if (readOut.isEmpty()) reply.text else MessageGate.besides(reply.text), com.masterchief.v2.skills.SkillApproval.takeReadBack(appContext), readOut).filter { it.isNotBlank() }.joinToString("\n\n")
            val answer = ChatMessage(false, text2, tag, photos, setting?.name, com.masterchief.v2.ai.SettingsControl.take())
            f.update { it.copy(messages = it.messages + answer, busy = false, holo = if (spoken) it.holo else HoloState.SPEAKING) }
            persist(p, answer)
            val shown = if (readOut.isEmpty()) null else MessageGate.onScreen()
            if (shown == null) Mission.end(reply.text)
            else Mission.offer(appContext, shown.second, shown.third,
                onYes = { com.masterchief.v2.actions.Approvals.approve(appContext, shown.first) },
                onNo = { com.masterchief.v2.actions.Approvals.cancel(appContext, shown.first) })
            Learner.learn(appContext, text, reply.text)
            if (teach && !Mission.stopped && Offline.on(appContext)) runCatching { Learned.teach(appContext, text, calls) }
            runCatching { com.masterchief.v2.extras.Medals.add(appContext, "first_contact"); com.masterchief.v2.extras.Medals.add(appContext, "hundred") }
            if (!spoken) sounds.play(if (p == Persona.CORTANA) Sfx.REPLY else Sfx.CHIEF)
            Outcome(text2, true)
        } catch (e: kotlinx.coroutines.CancellationException) {
            f.update { it.copy(messages = it.messages + ChatMessage(false, "Stopped before it finished.", ERROR), busy = false, holo = HoloState.IDLE) }
            Mission.end("Stopped before it finished.")
            throw e
        } catch (e: StoppedByUser) {
            val msg = listOf(STOPPED, Mission.progress()).filter { it.isNotBlank() }.joinToString(" ")
            val m = ChatMessage(false, msg, SPARTAN)
            f.update { it.copy(messages = it.messages + m, busy = false, holo = if (spoken) it.holo else HoloState.IDLE) }
            persist(p, m)
            Mission.end(msg)
            Outcome(msg, false)
        } catch (e: Exception) {
            val dropped = e is NoConnection
            if (dropped) troubleAt = System.currentTimeMillis()
            val blame = if (dropped) NetHealth.blame() else ""
            val why = listOf(e.message ?: "Something went wrong", blame).filter { it.isNotBlank() }.joinToString(". ")
            val msg = when {
                !Mission.begun -> why
                dropped -> "The connection dropped partway, so I stopped. ${Mission.progress()} I won't carry on by myself. ($why)"
                else -> "$why ${Mission.progress()}"
            }
            f.update { it.copy(messages = it.messages + ChatMessage(false, msg, ERROR), busy = false, holo = if (spoken) it.holo else HoloState.IDLE) }
            Mission.end("⚠ $msg")
            sounds.play(Sfx.ERROR)
            Outcome(msg, false, neverStarted = dropped && !Mission.begun && used.isEmpty())
        } finally {
            Mission.finished(control)
        }
    }

    companion object {
        /** May Cortana and Chief see the user's recent chat with each other? The switch is in AI & memory → Memory. */
        fun sharing(c: android.content.Context) = c.getSharedPreferences("memory_prefs", 0).getBoolean("share_chats", true)
        fun setSharing(c: android.content.Context, on: Boolean) = c.getSharedPreferences("memory_prefs", 0).edit().putBoolean("share_chats", on).apply()

        const val ERROR = "error"
        const val NOTE = "status"
        /** Tag on answers Spartan gives itself, without the AI. */
        const val SPARTAN = "Spartan OS"
        /** Tag on answers from the AI on this phone. */
        const val OFFLINE = "Offline AI on this phone · can be wrong"
        const val STOPPED = "Stopped."
        /** A spoken order must get its first answer from the AI within this. */
        private const val FIRST_ANSWER_MS = 60_000L
        /** Tag on answers the live voice gave itself. */
        const val LIVE = "Gemini Live"
    }
}
