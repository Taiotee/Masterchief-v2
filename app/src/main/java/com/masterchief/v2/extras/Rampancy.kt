package com.masterchief.v2.extras

import android.content.Context
import com.masterchief.v2.SpartanApp
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** "Rampancy monitor": how hard Spartan OS's own AI is working — calls, size, errors, fallbacks — per day. */
object Rampancy {
    private const val PREFS = "rampancy"
    private fun day(t: Long = System.currentTimeMillis()) = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(t))

    @Synchronized
    fun record(role: String, model: String, charsIn: Int, charsOut: Int, ok: Boolean, backup: Boolean) {
        val c = runCatching { SpartanApp.instance }.getOrNull() ?: return
        val p = c.getSharedPreferences(PREFS, 0)
        val key = day()
        val o = JSONObject(p.getString(key, "{}") ?: "{}")
        fun inc(k: String, by: Long = 1) = o.put(k, o.optLong(k) + by)
        inc("calls"); inc("in", charsIn.toLong()); inc("out", charsOut.toLong())
        if (!ok) inc("errors")
        if (backup) inc("backup")
        inc("role_$role")
        inc("model_${model.take(60)}")
        p.edit().putString(key, o.toString()).apply()
        // keep 60 days
        p.all.keys.filter { it < day(System.currentTimeMillis() - 60 * 86_400_000L) }.forEach { p.edit().remove(it).apply() }
    }

    fun report(c: Context, days: Int = 7): String {
        val p = c.getSharedPreferences(PREFS, 0)
        var calls = 0L; var inC = 0L; var outC = 0L; var errors = 0L; var backup = 0L
        val models = mutableMapOf<String, Long>()
        val lines = mutableListOf<String>()
        for (i in 0 until days) {
            val k = day(System.currentTimeMillis() - i * 86_400_000L)
            val o = JSONObject(p.getString(k, "{}") ?: "{}")
            calls += o.optLong("calls"); inC += o.optLong("in"); outC += o.optLong("out"); errors += o.optLong("errors"); backup += o.optLong("backup")
            o.keys().asSequence().filter { it.startsWith("model_") }.forEach { models[it.removePrefix("model_")] = (models[it.removePrefix("model_")] ?: 0) + o.optLong(it) }
            if (i < 3) lines += "$k: ${o.optLong("calls")} calls, ${o.optLong("errors")} errors"
        }
        val tokens = (inC + outC) / 4
        return "RAMPANCY MONITOR — last $days days\nAI calls: $calls · ≈${"%,d".format(tokens)} tokens · errors: $errors" +
            (if (calls > 0) " (${errors * 100 / calls}%)" else "") + " · backup model used: $backup\n" +
            "Models: " + models.entries.sortedByDescending { it.value }.take(5).joinToString { "${it.key} ×${it.value}" } + "\n" +
            lines.joinToString("\n") +
            "\nStatus: " + when {
                calls > 0 && errors * 100 / calls > 20 -> "UNSTABLE — many AI errors; check the model or key in AI Core."
                tokens > 2_000_000 -> "RUNNING HOT — heavy AI use this week; watch your spend."
                else -> "Stable."
            }
    }
}
