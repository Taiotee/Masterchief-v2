package com.masterchief.v2.messages

import android.app.KeyguardManager
import android.content.Context
import com.masterchief.v2.actions.Approvals
import com.masterchief.v2.messages.MessageRules.Decision
import com.masterchief.v2.voice.VoiceRules

/**
 * Nothing is sent in the user's name until they've heard it and said so. The AI can only draft: Spartan reads the real
 * draft out itself, and checks the user's own words itself ([MessageRules.decide]). [handle] is only given what the
 * user typed in the chat or said into the microphone, never text from the AI, a scheduled job, a notification or
 * another app. The card in the chat (Send, with the fingerprint if that's on) does the same by hand.
 */
object MessageGate {
    private const val FRESH_MS = 10 * 60_000L

    private class Draft(
        val id: Long, val kind: String, val who: String, val text: String, val why: String?,
        val key: String, val inApp: String?, val then: String?,
    )

    private val drafts = java.util.concurrent.CopyOnWriteArrayList<Draft>()
    private val fresh = java.util.concurrent.CopyOnWriteArrayList<Long>()      // drafted in the answer being given
    @Volatile private var current = 0L
    @Volatile private var askedAt = 0L
    /** The last thing Spartan said about the waiting message. */
    @Volatile private var prompt = ""

    /** Told to the AI: it has done its part. */
    const val WAITING =
        "WAITING FOR THE USER. NOT sent. Spartan now reads the message out to the user word for word and takes their spoken approval itself. " +
            "Don't repeat the message, don't ask for approval and never say it was sent."
    const val HELD = "A message is waiting for the user's approval, so nothing more can be done on screen in this request. End your turn now; " +
        "the rest is carried on after they approve."

    private fun waiting(): List<Draft> {
        val state = Approvals.items.value.associate { it.id to it.state }
        drafts.removeAll { state[it.id] != Approvals.State.WAITING && state[it.id] != Approvals.State.RUNNING }
        return drafts.filter { state[it.id] == Approvals.State.WAITING }
    }

    /**
     * Holds a message for approval. [key]: the conversation it's for; a new draft for the same one replaces the old.
     * [inApp]: the app it's typed in, if it is. [then]: what is left of the user's request after it's sent.
     */
    fun hold(
        c: Context, icon: String, title: String, kind: String, who: String, text: String, key: String,
        why: String? = null, inApp: String? = null, then: String? = null, send: suspend () -> String,
    ): String {
        val old = waiting().filter { it.key == key || (inApp != null && it.inApp != null) || (correcting && it.id !in fresh) }
        old.forEach { Approvals.cancel(c, it.id); drafts.remove(it); fresh.remove(it.id) }
        val id = Approvals.request(c, icon, title, text, send)
        drafts += Draft(id, kind, who, text, why ?: MessageRules.sensitive(text), key, inApp, then?.takeIf { it.isNotBlank() })
        fresh += id
        return WAITING + (if (old.isEmpty()) "" else " It REPLACED the unsent message to ${old.joinToString { it.who }}. If the user wanted both sent, put everything in one message.")
    }

    /** A new request begins: drafts from one that was cut short are only on their cards now. */
    fun begin(correcting: Boolean = false) { fresh.clear(); this.correcting = correcting }
    /** The request being answered corrects a misheard one: a message drafted now takes the place of the wrong one, whoever that was for. */
    @Volatile private var correcting = false

    /** The request that was drafting was misheard: what it drafted goes. */
    fun dropFresh(c: Context) { waiting().filter { it.id in fresh }.forEach { Approvals.cancel(c, it.id); drafts.remove(it) }; fresh.clear() }

    /** The read-out for what this answer drafted, or "". */
    fun takeReadOut(): String {
        val now = waiting().filter { it.id in fresh }
        fresh.clear()
        return now.firstOrNull()?.let { read(it, now.size - 1) }.orEmpty()
    }

    /** What's left of the AI's own [reply] next to the read-out. */
    fun besides(reply: String): String = MessageRules.besides(reply, waiting().map { it.text })

    private fun read(d: Draft, more: Int): String {
        current = d.id; askedAt = System.currentTimeMillis()
        prompt = MessageRules.readOut(d.kind, d.who, d.text, d.why, more)
        return prompt
    }

    /** Is this (or does it end with) a read-out? It must be spoken in full, word for word. */
    fun isReadOut(text: String) = prompt.isNotEmpty() && text.trimEnd().endsWith(prompt)

    /** The read-out was written down but not spoken (a scheduled job, a call that had ended): it must be heard first. */
    fun notHeard() { askedAt = 0 }

    /** The app the message being asked about is typed in, with its title and text, for the panel over that app. */
    fun onScreen(): Triple<Long, String, String>? = waiting().firstOrNull { it.id == current && it.inApp != null }?.let { Triple(it.id, "${it.kind} to ${it.who}", it.text) }

    /** Would these words answer the question that was just asked? */
    fun answeredBy(said: String): Boolean = pending()?.let { MessageRules.decide(said, it.who, true, it.why != null) != Decision.NONE } == true

    private fun pending(): Draft? = waiting().firstOrNull { it.id == current && System.currentTimeMillis() - askedAt < FRESH_MS }

    /** How long to keep listening after [reply]: a read-out (of a message or a skill) always waits for the answer. */
    fun followUp(reply: String, seconds: Int): Int = if (isReadOut(reply) || com.masterchief.v2.skills.SkillApproval.awaits(reply)) maxOf(seconds, 10) else seconds

    class Answer(val reply: String, val then: String?)

    /** Spartan's answer if [said] is about the waiting message, or null to carry on as normal. */
    suspend fun handle(c: Context, said: String, lastSaid: String, sure: Boolean = true): Answer? {
        val all = waiting()
        val d = all.firstOrNull { it.id == current } ?: all.firstOrNull() ?: return null
        val justAsked = d.id == current && isReadOut(lastSaid) && System.currentTimeMillis() - askedAt < FRESH_MS
        val what = MessageRules.decide(said, d.who, justAsked, d.why != null)
        if (what == Decision.NONE) return null
        if (what == Decision.SEND && c.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true) {
            askedAt = System.currentTimeMillis()
            prompt = "Unlock your phone first, then tell me again. I don't send messages while it's locked."
            return Answer(prompt, null)
        }
        if (what == Decision.SEND && !sure) {
            askedAt = System.currentTimeMillis()
            prompt = "I need to be sure it's you before I send that. Say a full sentence, like: ${VoiceRules.SURE_SEND} Or tap Send in the chat."
            return Answer(prompt, null)
        }
        val rest = all - d
        fun next(text: String): String = rest.firstOrNull()?.let { "$text Next one. " + read(it, rest.size - 1) } ?: text
        return when (what) {
            Decision.SEND -> {
                com.masterchief.v2.screen.Mission.closeOffer()
                val (result, ok) = Approvals.approveNow(c, d.id)
                drafts.remove(d)
                Answer(next(result), d.then?.takeIf { ok && rest.isEmpty() })
            }
            Decision.CANCEL -> {
                com.masterchief.v2.screen.Mission.closeOffer()
                Approvals.cancel(c, d.id); drafts.remove(d)
                Answer(next("Okay, I haven't sent it." + (if (d.inApp != null) " The words are still in the box in ${d.inApp}." else "")), null)
            }
            Decision.READ -> Answer(read(d, rest.size), null)
            Decision.UNCLEAR -> { askedAt = System.currentTimeMillis(); prompt = MessageRules.askAgain(d.why != null); Answer(prompt, null) }
            Decision.NONE -> null
        }
    }

    /** The live voice only gave its own wording, not the user's words: that can't approve anything. */
    fun unheard(understood: String): String? {
        val d = pending() ?: return null
        if (MessageRules.decide(understood, d.who, true, false) !in setOf(Decision.SEND, Decision.UNCLEAR)) return null
        prompt = MessageRules.askAgain(d.why != null)
        return prompt
    }

    /** Sent from its card instead: what was left of the request, if anything. */
    fun takeThen(id: Long): String? = drafts.firstOrNull { it.id == id }?.let { drafts.remove(it); it.then }
}
