package com.masterchief.v2.skills

import android.app.KeyguardManager
import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Switching a skill on by saying so. The AI is not involved: Spartan reads the saved steps out itself, and checks the
 * user's own words itself ([SkillRules.decide]). [handle] is only given what the user typed in the chat or said into
 * the microphone, never text from the AI, a scheduled job, a notification, a shared file or another app.
 */
object SkillApproval {
    private const val FRESH_MS = 10 * 60_000L

    @Volatile private var draft = 0L
    @Volatile private var readId = 0L
    @Volatile private var readAt = 0L
    @Volatile private var readText = ""

    /** The AI has just drafted this skill. */
    internal fun drafted(id: Long) { draft = id }

    /** The read-out for a skill drafted in this answer, or "" if there wasn't one. */
    fun takeReadBack(c: Context): String {
        val id = draft; draft = 0
        return Skills.byId(c, id)?.takeIf { !it.approved }?.let { read(it) }.orEmpty()
    }

    /** Is this (or does it end with) a read-out? It must be spoken in full, word for word. */
    fun isReadBack(text: String) = readText.isNotEmpty() && text.trimEnd().endsWith(readText)

    private fun read(s: Skills.Skill): String {
        readText = SkillRules.readBack(s.name, s.trigger, s.steps, Skills.whenText(s))
        readId = s.id; readAt = System.currentTimeMillis()
        return readText
    }

    /** Spartan's answer if [said] is about approving a skill, or null to carry on as normal. [since]: what Spartan said since the user last spoke. */
    fun handle(c: Context, said: String, since: List<String>, sure: Boolean = true): String? {
        val skills = Skills.all(c)
        if (skills.isEmpty()) return null
        val fresh = readId.takeIf { System.currentTimeMillis() - readAt < FRESH_MS }
        val d = SkillRules.decide(said, skills.map { SkillRules.Item(it.id, it.name, it.trigger, it.approved) }, fresh, since.any { awaits(it) }, since.joinToString(" "),
            other = com.masterchief.v2.actions.Approvals.items.value.any { it.state == com.masterchief.v2.actions.Approvals.State.WAITING })
        if (d == SkillRules.Decision.None) return null
        if (d !is SkillRules.Decision.AlreadyOn && c.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true)
            return LOCKED
        if (d is SkillRules.Decision.Approve && !sure) return UNSURE
        return when (d) {
            is SkillRules.Decision.Approve -> {
                Skills.approve(c, d.id, true)
                readId = 0; readText = ""
                val s = Skills.byId(c, d.id)
                when {
                    s == null || !s.approved -> "I couldn't switch that skill on."
                    s.time == null -> "“${s.name}” is on. Say “${s.trigger}” to run it."
                    s.armed == 0L -> "“${s.name}” is on, but its time has already passed, so it won't run by itself."
                    else -> "“${s.name}” is on. It next runs ${SimpleDateFormat("EEEE d MMMM 'at' HH:mm", Locale.getDefault()).format(Date(s.armed))}."
                }
            }
            is SkillRules.Decision.ReadFirst -> Skills.byId(c, d.id)?.let { read(it) }
            is SkillRules.Decision.AlreadyOn -> "“${Skills.byId(c, d.id)?.name}” is already on."
            is SkillRules.Decision.Unclear -> ASK
            SkillRules.Decision.Which -> "These skills are waiting: ${skills.filter { !it.approved }.joinToString { "“${it.name}”" }}. Tell me which one, by name, and I'll read it to you."
            SkillRules.Decision.None -> null
        }
    }

    /** Was [text] Spartan waiting for an approval? The microphone then stays open for the answer. */
    fun awaits(text: String) = isReadBack(text) || text == ASK || text == LOCKED || text == UNSURE

    /** These words may be about a skill that is waiting: they are Spartan's to deal with, never the live voice's. */
    fun answeredBy(c: Context, said: String) = SkillRules.soundsLikeApproval(said) && Skills.all(c).any { !it.approved }

    /** The live voice only gave its own wording, not the user's words. */
    fun unheard(understood: String): String? =
        if (SkillRules.soundsLikeApproval(understood) && readId > 0 && System.currentTimeMillis() - readAt < FRESH_MS) ASK else null

    private const val LOCKED = "Unlock your phone first, then tell me again. I don't switch skills on while it's locked."
    private const val UNSURE = "I need to be sure it's you before I switch that on. Tell me again in a full sentence, with the skill's name, that it has your approval. Or tap Approve."
    private const val ASK = SkillRules.ASK
}
