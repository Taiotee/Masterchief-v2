package com.masterchief.v2.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager

/**
 * The user said something out loud to Cortana or Chief, so the answer is heard, even with the media volume at zero: it goes up
 * while they speak and straight back afterwards. Also for the briefings, which the user wants heard on silent; for nothing else
 * Spartan says by itself.
 */
internal object Loud {
    private var holds = 0
    private fun p(c: Context) = c.getSharedPreferences("loud", 0)
    private fun am(c: Context) = c.getSystemService(AudioManager::class.java)

    /** [sure]: it was surely the user. Otherwise the volume only goes up a little. */
    @Synchronized fun on(c: Context, sure: Boolean = true) {
        if (holds++ > 0 || MicRoute.usage() != AudioAttributes.USAGE_ASSISTANT) return        // a headset in a call has its own volume
        runCatching {
            val am = am(c)
            if (am.getStreamVolume(AudioManager.STREAM_MUSIC) > 0) return
            val level = (am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) * (if (sure) 2 else 1) / 5).coerceAtLeast(1)
            p(c).edit().putInt("lifted", level).apply()
            am.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0)
        }
    }

    @Synchronized fun off(c: Context) { if (holds > 0 && --holds == 0) settle(c) }

    /** Back to zero, unless the user has changed the volume meanwhile. Also at the start, in case Spartan was stopped in the middle. */
    @Synchronized fun settle(c: Context) {
        val level = p(c).getInt("lifted", 0)
        if (level == 0 || holds > 0) return
        p(c).edit().remove("lifted").apply()
        runCatching { am(c).let { if (it.getStreamVolume(AudioManager.STREAM_MUSIC) == level) it.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0) } }
    }

    /** What is said out loud for [reply]: on a silent phone a private answer stays in the chat, unless they ask to hear it. */
    fun spoken(c: Context, asked: String, reply: String): String = if (keep(c, asked, reply)) Discreet.INSTEAD else reply
    /** A message or skill waiting for the user's approval is always read out. */
    fun keep(c: Context, asked: String, reply: String) = com.masterchief.v2.auto.Pocket.quietNow(c) && Discreet.hide(asked, reply) &&
        !com.masterchief.v2.messages.MessageGate.isReadOut(reply) && !com.masterchief.v2.skills.SkillApproval.awaits(reply)

    suspend fun <T> answering(c: Context, sure: Boolean = true, block: suspend () -> T): T { on(c, sure); try { return block() } finally { off(c) } }
}
