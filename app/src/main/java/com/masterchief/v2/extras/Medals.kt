package com.masterchief.v2.extras

import android.content.Context
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.sound.Sfx

/** Service medals: small, original honours for things done together. */
object Medals {

    data class Medal(val id: String, val name: String, val icon: String, val how: String, val goal: Int = 1)

    val all = listOf(
        Medal("first_contact", "First Contact", "◈", "Your first conversation with Cortana"),
        Medal("hundred", "Hundred Club", "⬢", "100 conversations", 100),
        Medal("operator", "Operator", "⌖", "Master Chief completes a mission in another app"),
        Medal("courier", "Courier", "➤", "10 messages sent and confirmed in other apps", 10),
        Medal("clean_sweep", "Clean Sweep", "✦", "Free 1 GB with automatic clean-up", 1024),
        Medal("early_riser", "Early Riser", "☀", "7 morning briefings", 7),
        Medal("budget_hawk", "Budget Hawk", "◐", "Set your first budget"),
        Medal("spotter", "Spotter", "◎", "A price alert fires"),
        Medal("watchkeeper", "Watchkeeper", "⛨", "Watch a wallet"),
        Medal("shield_up", "Shield Up", "⛊", "Cortana catches a scam"),
        Medal("field_notes", "Field Notes", "✎", "Transcribe a recording or voice note"),
        Medal("architect", "Architect", "⚙", "Approve a change Cortana built herself"),
        Medal("skill_smith", "Skill Smith", "⚒", "Teach Cortana a new skill"),
        Medal("iron_will", "Iron Will", "⛰", "Walk 10,000 steps in a day"),
    )

    private const val PREFS = "medals"

    fun progress(c: Context, id: String) = c.getSharedPreferences(PREFS, 0).getInt("p_$id", 0)
    fun earned(c: Context, id: String) = c.getSharedPreferences(PREFS, 0).getLong("t_$id", 0) > 0

    /** Adds progress toward a medal; awards it (sound + notification) when the goal is reached. */
    fun add(c: Context, id: String, by: Int = 1) {
        val m = all.firstOrNull { it.id == id } ?: return
        val p = c.getSharedPreferences(PREFS, 0)
        if (p.getLong("t_$id", 0) > 0) return
        val now = p.getInt("p_$id", 0) + by
        p.edit().putInt("p_$id", now).apply()
        if (now >= m.goal) {
            p.edit().putLong("t_$id", System.currentTimeMillis()).apply()
            runCatching { SpartanApp.instance.sounds.play(Sfx.MISSION_DONE, 0.8f) }
            com.masterchief.v2.finance.MoneyWatch.notify(
                c, "${m.icon} Medal earned: ${m.name}", m.how, 51000 + all.indexOf(m), Sfx.MISSION_DONE,
                ask = "I just earned the ${m.name} medal — what other medals can I get?",
                channel = "medals", channelName = "Medals",
            )
        }
    }

    fun award(c: Context, id: String) = add(c, id, all.firstOrNull { it.id == id }?.goal ?: 1)

    fun text(c: Context): String = "MEDALS (${all.count { earned(c, it.id) }}/${all.size}):\n" + all.joinToString("\n") { m ->
        (if (earned(c, m.id)) "✓ " else "· ") + "${m.name} — ${m.how}" + if (!earned(c, m.id) && m.goal > 1) " (${progress(c, m.id)}/${m.goal})" else ""
    }
}
