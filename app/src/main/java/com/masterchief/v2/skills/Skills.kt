package com.masterchief.v2.skills

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.masterchief.v2.extras.Medals
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Skills: little procedures the user teaches Cortana ("when I say 'wind down', dim the screen, turn on
 * Do Not Disturb and set an alarm for 6:30"), and jobs to do at a time ("at 12:00, send me…"). The AI can draft
 * one, but it does nothing until the user approves it: out loud or typed (see [SkillApproval]), or with the button in
 * Systems → Updates & developer. The AI has no way to approve one itself.
 */
object Skills {

    data class Skill(
        val id: Long, val name: String, val trigger: String, val steps: List<String>,
        val time: String?,            // "HH:mm", optional
        val days: String?,            // e.g. "mon-fri", "sat,sun"; null = every day
        val persona: String,          // CORTANA or CHIEF
        val approved: Boolean, val lastRun: Long = 0,
        val date: String? = null,     // yyyy-MM-dd: once, on that day
        val armed: Long = 0,          // the run its alarm is set for
        val lastSlot: Long = 0,       // the latest run already started or reported
        val running: Long = 0,        // the run in progress, so one cut short by the phone is noticed
        val lastResult: String = "",
        val aloud: Boolean? = null,    // the user's choice; null = as the name and steps suggest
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
                            o.optString("date").ifBlank { null }, o.optLong("armed"), o.optLong("lastSlot"), o.optLong("running"), o.optString("lastResult"),
                            when (o.optString("aloud")) { "yes" -> true; "no" -> false; else -> null },
                        )
                    }
                }.getOrDefault(emptyList())
                loaded = true
            }
        }
        return _list.value
    }

    fun byId(c: Context, id: Long): Skill? = all(c).firstOrNull { it.id == id }

    @Synchronized internal fun update(c: Context, id: Long, f: (Skill) -> Skill) = save(c, all(c).map { if (it.id == id) f(it) else it })

    private fun save(c: Context, l: List<Skill>) {
        _list.value = l
        val a = JSONArray()
        l.forEach { s ->
            a.put(JSONObject().put("id", s.id).put("name", s.name).put("trigger", s.trigger).put("steps", JSONArray(s.steps))
                .put("time", s.time ?: "").put("days", s.days ?: "").put("persona", s.persona).put("approved", s.approved).put("lastRun", s.lastRun)
                .put("date", s.date ?: "").put("armed", s.armed).put("lastSlot", s.lastSlot).put("running", s.running).put("lastResult", s.lastResult)
                .put("aloud", when (s.aloud) { true -> "yes"; false -> "no"; null -> "" }))
        }
        file(c).writeText(a.toString())
    }

    private fun find(c: Context, which: String): Skill? = all(c).let { l ->
        l.firstOrNull { it.id.toString() == which.trim() } ?: l.firstOrNull { it.name.equals(which.trim(), true) }
            ?: l.firstOrNull { it.name.contains(which.trim(), true) || it.trigger.contains(which.trim(), true) }
    }

    /** Whether its result is spoken. */
    fun aloud(s: Skill) = s.aloud ?: SkillRules.aloud(s.name, s.steps)
    fun setAloud(c: Context, id: Long, v: Boolean) = update(c, id) { it.copy(aloud = v) }

    /** When it runs, in words, or null if only when asked. */
    fun whenText(s: Skill): String? = s.time?.let { t ->
        if (s.date != null) "once, on ${s.date} at $t"
        else (s.days?.takeUnless { it in setOf("daily", "every day", "everyday") }?.let { "on $it" } ?: "every day") + " at $t"
    }

    /** Drafted by the AI or the user. Saved UNAPPROVED: it can't run until the user approves it. */
    @Synchronized
    fun create(c: Context, name: String, trigger: String?, steps: List<String>, time: String?, days: String?, persona: String?, date: String? = null): String {
        if (name.isBlank() || steps.isEmpty()) return "A skill needs a name and at least one step."
        if (steps.size > 15) return "Keep a skill to 15 steps or fewer."
        val t = time?.trim()?.takeIf { it.isNotBlank() }?.let { Regex("^(\\d{1,2}):(\\d{2})$").find(it) ?: return "Give the time as HH:mm, e.g. 07:30." }
            ?.let { "%02d:%s".format(it.groupValues[1].toInt().coerceIn(0, 23), it.groupValues[2]) }
        val on = date?.trim()?.ifBlank { null }
        val d = days?.trim()?.lowercase()?.ifBlank { null }.takeIf { on == null }
        if (on != null && t == null) return "A one-time job needs a time (HH:mm) as well as the date."
        if (t != null && SkillRules.nextRun(t, d, on, System.currentTimeMillis()) == null)
            return "That time never comes: check the date (yyyy-MM-dd, in the future) or the days (mon-fri, weekends, sat,sun)."
        val s = Skill(System.currentTimeMillis(), name.trim().take(40), trigger?.trim().orEmpty().ifBlank { name.trim() }, steps.map { it.trim().take(300) },
            t, d, if (persona.equals("chief", true)) "CHIEF" else "CORTANA", approved = false, date = on)
        all(c).filter { it.name.equals(s.name, true) }.forEach { disarm(c, it.id) }
        save(c, all(c).filterNot { it.name.equals(s.name, true) } + s)
        Medals.award(c, "skill_smith")
        SkillApproval.drafted(s.id)
        return "Skill “${s.name}” drafted${whenText(s)?.let { " ($it)" } ?: ""}. It is NOT active yet. Spartan now reads its steps to the user by itself, right after " +
            "your reply, and asks for their approval. So reply with one short sentence at most: don't list the steps, don't ask for approval, and never say it's on. " +
            "You can't approve it, and a “yes” to you doesn't."
    }

    /** Only from the user's own hand or voice: the button in Systems, or [SkillApproval]. */
    fun approve(c: Context, id: Long, ok: Boolean) {
        update(c, id) { it.copy(approved = ok, armed = 0) }
        if (ok) schedule(c) else disarm(c, id)
    }

    @Synchronized
    fun delete(c: Context, id: Long) { disarm(c, id); save(c, all(c).filterNot { it.id == id }) }

    fun delete(c: Context, which: String): String {
        val s = find(c, which) ?: return "No skill matches “$which”."
        delete(c, s.id); return "Deleted the skill “${s.name}”."
    }

    fun describe(s: Skill) = "• ${s.name}${if (s.approved) "" else " (awaiting approval)"} — say “${s.trigger}”" +
        (whenText(s)?.let { " · runs $it" } ?: "") + (if (s.lastResult.isNotBlank()) " · last: ${s.lastResult}" else "") + " · ${s.persona.lowercase()}\n" +
        s.steps.mapIndexed { i, st -> "    ${i + 1}. $st" }.joinToString("\n")

    fun listText(c: Context): String = all(c).takeIf { it.isNotEmpty() }?.joinToString("\n") { describe(it) }
        ?: "No skills yet. The user can teach one: 'when I say X, do A, B and C'."

    fun run(c: Context, which: String): String {
        val s = find(c, which) ?: return "No skill matches “$which”. Skills: ${all(c).joinToString { it.name }.ifEmpty { "none" }}"
        if (!s.approved) {
            SkillApproval.drafted(s.id)
            return "The skill “${s.name}” isn't approved yet, so nothing was run. Spartan now reads it to the user and takes their spoken approval itself, right after " +
                "your reply. Reply with one short sentence at most, don't ask for approval, and don't send them to a button or to Systems."
        }
        update(c, s.id) { it.copy(lastRun = System.currentTimeMillis()) }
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

    // ---------------------------------------------------------------- running by itself

    private fun alarm(c: Context, id: Long, slot: Long) = PendingIntent.getBroadcast(
        c, (id % Int.MAX_VALUE).toInt(),
        Intent(c, com.masterchief.v2.auto.AutoReceiver::class.java).setAction(com.masterchief.v2.auto.AutoReceiver.ACTION_SKILL).putExtra("id", id).putExtra("slot", slot),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun disarm(c: Context, id: Long) = c.getSystemService(AlarmManager::class.java).cancel(alarm(c, id, 0))

    /**
     * Sets an exact alarm for the next run of every approved skill with a time, and starts any run whose alarm
     * never came (phone off, or the alarm was lost). Safe to call at any time.
     */
    @Synchronized
    fun schedule(c: Context) {
        val timed = all(c).filter { it.time != null && it.approved }
        if (timed.isEmpty()) { WorkManager.getInstance(c).cancelUniqueWork("skills"); return }
        val now = System.currentTimeMillis()
        for (s in timed) {
            if (s.armed in 1..now && s.armed > s.lastSlot) SkillJob.enqueue(c, s.id, s.armed)
            val next = SkillRules.nextRun(s.time!!, s.days, s.date, now) ?: 0L
            if (next != s.armed) update(c, s.id) { it.copy(armed = next) }
            if (next > 0) com.masterchief.v2.auto.Alarms.exact(c, next, alarm(c, s.id, next))
        }
        // a safety net in case the phone drops an alarm
        WorkManager.getInstance(c).enqueueUniquePeriodicWork(
            "skills", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<SkillWorker>(15, TimeUnit.MINUTES).setConstraints(Constraints.NONE).build()
        )
    }
}

/** Every 15 minutes: checks that every alarm is set and no run was lost. */
class SkillWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        Skills.schedule(applicationContext)
        return Result.success()
    }
}
