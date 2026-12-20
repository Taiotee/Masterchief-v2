package com.masterchief.v2.skills

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.conversation.Persona
import com.masterchief.v2.extras.Medals
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Calendar
import java.util.concurrent.TimeUnit

/**
 * Skills: little procedures the user teaches Cortana ("when I say 'wind down', dim the screen, turn on
 * Do Not Disturb and set an alarm for 6:30"). The AI can draft one, but it does nothing until the user
 * approves it in Systems → Updates & developer. Approved skills can also run on a schedule.
 */
object Skills {

    data class Skill(
        val id: Long, val name: String, val trigger: String, val steps: List<String>,
        val time: String?,            // "HH:mm" daily, optional
        val days: String?,            // e.g. "mon-fri", "sat,sun"; null = every day
        val persona: String,          // CORTANA or CHIEF
        val approved: Boolean, val lastRun: Long = 0,
    )

    private val _list = MutableStateFlow<List<Skill>>(emptyList())
    val list: StateFlow<List<Skill>> = _list
    private var loaded = false

    private fun file(c: Context) = File(c.filesDir, "skills.json")

    fun all(c: Context): List<Skill> {
        if (!loaded) synchronized(this) {
            if (!loaded) {
                _list.value = runCatching {
                    val a = JSONArray(file(c).readText())
                    (0 until a.length()).map { i ->
                        val o = a.getJSONObject(i)
                        Skill(
                            o.getLong("id"), o.getString("name"), o.optString("trigger"),
                            o.getJSONArray("steps").let { s -> (0 until s.length()).map { s.getString(it) } },
                            o.optString("time").ifBlank { null }, o.optString("days").ifBlank { null },
                            o.optString("persona", "CORTANA"), o.optBoolean("approved"), o.optLong("lastRun"),
                        )
                    }
                }.getOrDefault(emptyList())
                loaded = true
            }
        }
        return _list.value
    }

    private fun save(c: Context, l: List<Skill>) {
        _list.value = l
        val a = JSONArray()
        l.forEach { s ->
            a.put(JSONObject().put("id", s.id).put("name", s.name).put("trigger", s.trigger).put("steps", JSONArray(s.steps))
                .put("time", s.time ?: "").put("days", s.days ?: "").put("persona", s.persona).put("approved", s.approved).put("lastRun", s.lastRun))
        }
        file(c).writeText(a.toString())
    }

    private fun find(c: Context, which: String): Skill? = all(c).let { l ->
        l.firstOrNull { it.id.toString() == which.trim() } ?: l.firstOrNull { it.name.equals(which.trim(), true) }
            ?: l.firstOrNull { it.name.contains(which.trim(), true) || it.trigger.contains(which.trim(), true) }
    }

    /** Drafted by the AI or the user. Saved UNAPPROVED: it can't run until the user approves it. */
    fun create(c: Context, name: String, trigger: String?, steps: List<String>, time: String?, days: String?, persona: String?): String {
        if (name.isBlank() || steps.isEmpty()) return "A skill needs a name and at least one step."
        if (steps.size > 15) return "Keep a skill to 15 steps or fewer."
        val t = time?.trim()?.takeIf { it.isNotBlank() }?.let { Regex("^(\\d{1,2}):(\\d{2})$").find(it) ?: return "Give the time as HH:mm, e.g. 07:30." }
            ?.let { "%02d:%s".format(it.groupValues[1].toInt().coerceIn(0, 23), it.groupValues[2]) }
        val s = Skill(System.currentTimeMillis(), name.trim().take(40), trigger?.trim().orEmpty().ifBlank { name.trim() }, steps.map { it.trim().take(300) },
            t, days?.trim()?.lowercase()?.ifBlank { null }, if (persona.equals("chief", true)) "CHIEF" else "CORTANA", approved = false)
        save(c, all(c).filterNot { it.name.equals(s.name, true) } + s)
        Medals.award(c, "skill_smith")
        schedule(c)
        return "Skill “${s.name}” drafted (${s.steps.size} steps${t?.let { ", runs at $it" + (s.days?.let { d -> " $d" } ?: " daily") } ?: ""}). " +
            "It is NOT active yet — the user must approve it in Systems → Updates & developer. Tell them."
    }

    fun approve(c: Context, id: Long, ok: Boolean) = save(c, all(c).map { if (it.id == id) it.copy(approved = ok) else it })
    fun delete(c: Context, id: Long) = save(c, all(c).filterNot { it.id == id })

    fun delete(c: Context, which: String): String {
        val s = find(c, which) ?: return "No skill matches “$which”."
        delete(c, s.id); return "Deleted the skill “${s.name}”."
    }

    fun describe(s: Skill) = "• ${s.name}${if (s.approved) "" else " (awaiting approval)"} — say “${s.trigger}”" +
        (s.time?.let { " · auto at $it" + (s.days?.let { d -> " ($d)" } ?: "") } ?: "") + " · ${s.persona.lowercase()}\n" +
        s.steps.mapIndexed { i, st -> "    ${i + 1}. $st" }.joinToString("\n")

    fun listText(c: Context): String = all(c).takeIf { it.isNotEmpty() }?.joinToString("\n") { describe(it) }
        ?: "No skills yet. The user can teach one: 'when I say X, do A, B and C'."

    fun run(c: Context, which: String): String {
        val s = find(c, which) ?: return "No skill matches “$which”. Skills: ${all(c).joinToString { it.name }.ifEmpty { "none" }}"
        if (!s.approved) return "The skill “${s.name}” hasn't been approved yet — ask the user to approve it in Systems → Updates & developer."
        save(c, all(c).map { if (it.id == s.id) it.copy(lastRun = System.currentTimeMillis()) else it })
        return "RUN SKILL “${s.name}” — carry out these steps now, in order, with your tools, then report briefly:\n" +
            s.steps.mapIndexed { i, st -> "${i + 1}. $st" }.joinToString("\n")
    }

    /** Added to the AI's memory so a trigger phrase is recognised. Approved skills only. */
    fun context(c: Context): String {
        val ok = all(c).filter { it.approved }
        if (ok.isEmpty()) return ""
        return "\n\nUSER'S SKILLS (if the user says a trigger phrase, call run_skill with that name):\n" +
            ok.joinToString("\n") { "- “${it.trigger}” → ${it.name}" }
    }

    private fun dayMatches(days: String?, cal: Calendar): Boolean {
        if (days.isNullOrBlank() || days == "daily" || days == "every day") return true
        val names = listOf("sun", "mon", "tue", "wed", "thu", "fri", "sat")
        val today = cal.get(Calendar.DAY_OF_WEEK) - 1
        return days.split(',', ' ').filter { it.isNotBlank() }.any { part ->
            when {
                part == "weekdays" -> today in 1..5
                part == "weekends" -> today == 0 || today == 6
                '-' in part -> {
                    val (a, b) = part.split('-').map { p -> names.indexOfFirst { p.trim().startsWith(it) } }
                    a >= 0 && b >= 0 && (if (a <= b) today in a..b else today >= a || today <= b)
                }
                else -> names.indexOfFirst { part.trim().startsWith(it) } == today
            }
        }
    }

    /** Skills whose time has come (within the last 20 minutes, not yet run today). */
    fun due(c: Context): List<Skill> {
        val now = Calendar.getInstance()
        val startOfDay = (now.clone() as Calendar).apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0) }.timeInMillis
        return all(c).filter { s ->
            val t = s.time ?: return@filter false
            if (!s.approved || s.lastRun >= startOfDay || !dayMatches(s.days, now)) return@filter false
            val (h, m) = t.split(':').map { it.toInt() }
            val mins = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE) - (h * 60 + m)
            mins in 0..20
        }
    }

    fun schedule(c: Context) {
        if (all(c).none { it.time != null }) return
        WorkManager.getInstance(c).enqueueUniquePeriodicWork(
            "skills", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<SkillWorker>(15, TimeUnit.MINUTES).setConstraints(Constraints.NONE).build()
        )
    }
}

class SkillWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val c = applicationContext
        for (s in Skills.due(c)) {
            val p = if (s.persona == "CHIEF") Persona.CHIEF else Persona.CORTANA
            runCatching { SpartanApp.instance.conversation.ask(p, "Run my skill “${s.name}” now (scheduled).", speak = false) }
            Skills.run(c, s.name)   // marks it as run today even if the ask was busy
        }
        return Result.success()
    }
}
