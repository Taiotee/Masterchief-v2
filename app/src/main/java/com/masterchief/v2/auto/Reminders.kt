package com.masterchief.v2.auto

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Reminders that fire at a time (once, daily, weekdays or weekly), spoken and shown as a notification. */
object Reminders {

    data class Reminder(val id: Long, val text: String, val at: Long, val repeat: String, val urgent: Boolean = false)

    private const val PREFS = "reminders"
    private val fmt get() = SimpleDateFormat("EEE d MMM HH:mm", Locale.getDefault())

    fun all(context: Context): List<Reminder> {
        val raw = context.getSharedPreferences(PREFS, 0).getString("list", "[]")
        return runCatching {
            val a = JSONArray(raw)
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                Reminder(o.getLong("id"), o.getString("text"), o.getLong("at"), o.optString("repeat", "none"), o.optBoolean("urgent"))
            }
        }.getOrDefault(emptyList()).sortedBy { it.at }
    }

    private val _changes = kotlinx.coroutines.flow.MutableStateFlow(0)
    /** Goes up whenever the list changes, so a list on screen stays right. */
    val changes: kotlinx.coroutines.flow.StateFlow<Int> = _changes

    private fun entry(r: Reminder) = ReminderMatch.Entry(r.id, r.text, r.at, r.repeat)

    private fun save(context: Context, list: List<Reminder>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("id", it.id).put("text", it.text).put("at", it.at).put("repeat", it.repeat).put("urgent", it.urgent)) }
        context.getSharedPreferences(PREFS, 0).edit().putString("list", a.toString()).apply()
        _changes.value++
    }

    fun describe(r: Reminder) = "#${r.id % 100000} ${fmt.format(Date(r.at))} — ${r.text}" + (if (r.repeat != "none") " (${r.repeat})" else "") + (if (r.urgent) " (urgent)" else "")

    /** "2026-12-14 15:00", "15:00" (next time it comes round), "in 20 minutes", "in 2 hours". */
    fun parseWhen(s: String): Long? {
        val t = s.trim().lowercase()
        Regex("""in\s+(\d+)\s*(min|minute|minutes|m|hour|hours|h|day|days|d)\b""").find(t)?.let { m ->
            val n = m.groupValues[1].toLong()
            val unit = when (m.groupValues[2].first()) { 'h' -> 3_600_000L; 'd' -> 86_400_000L; else -> 60_000L }
            return System.currentTimeMillis() + n * unit
        }
        for (p in listOf("yyyy-MM-dd HH:mm", "yyyy-MM-dd'T'HH:mm", "yyyy-MM-dd'T'HH:mm:ss", "yyyy-MM-dd HH:mm:ss")) {
            runCatching { SimpleDateFormat(p, Locale.US).apply { isLenient = false }.parse(s.trim())?.time }.getOrNull()?.let { return it }
        }
        Regex("""^(\d{1,2}):(\d{2})$""").find(t)?.let { m ->
            return nextAt(m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt())
        }
        return null
    }

    /** The next time the clock shows [minuteOfDay]. */
    fun nextAt(minuteOfDay: Int, from: Long = System.currentTimeMillis()): Long {
        val c = Calendar.getInstance().apply {
            timeInMillis = from
            set(Calendar.HOUR_OF_DAY, minuteOfDay / 60); set(Calendar.MINUTE, minuteOfDay % 60)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        if (c.timeInMillis <= from) c.add(Calendar.DAY_OF_YEAR, 1)
        return c.timeInMillis
    }

    @Synchronized
    fun add(context: Context, text: String, at: Long, repeat: String = "none", urgent: Boolean = false): String {
        if (at < System.currentTimeMillis() - 60_000) return "That time has already passed (${fmt.format(Date(at))}). Give a time in the future."
        val rep = repeat.lowercase().takeIf { it in setOf("daily", "weekdays", "weekly") } ?: "none"
        val r = Reminder(System.currentTimeMillis(), text.trim(), at, rep, urgent)
        all(context).firstOrNull { ReminderMatch.key(entry(it)) == ReminderMatch.key(entry(r)) }?.let {
            if (urgent && !it.urgent) return "Already set. " + setUrgent(context, setOf(it.id), true)
            return "Already set, so I didn't add it twice: " + describe(it)
        }
        save(context, all(context) + r)
        schedule(context, r)
        return "Reminder set: " + describe(r)
    }

    /**
     * Cancels reminders the way a person asks: by #number, by words in it ("the dentist one"), by its time
     * ("the 3 pm one", "noon", "tomorrow's"), or "all". Identical copies go together. When different ones match equally
     * well it asks which instead of guessing.
     */
    fun cancel(context: Context, what: String): String {
        val list = all(context)
        if (list.isEmpty()) return "There are no reminders to cancel."
        return when (val p = ReminderMatch.pick(list.map { entry(it) }, what)) {
            is ReminderMatch.Pick.Hit -> remove(context, p.ids.toSet())
            is ReminderMatch.Pick.Several -> "NOTHING CANCELLED YET: several different reminders match \"$what\". Ask the user which one, then cancel it by its # number:\n" +
                list.filter { it.id in p.ids }.joinToString("\n") { describe(it) }
            ReminderMatch.Pick.None -> "NOTHING CANCELLED: no reminder matches \"$what\". Current reminders (cancel by # number):\n" + list(context)
        }
    }

    /** Removes exactly these, then looks at the saved list again before saying so. */
    @Synchronized
    fun remove(context: Context, ids: Set<Long>): String {
        val list = all(context)
        val hit = list.filter { it.id in ids }
        hit.forEach { unschedule(context, it) }
        save(context, list - hit.toSet())
        val left = all(context).filter { it.id in ids }
        if (left.isNotEmpty()) return "COULDN'T REMOVE: " + left.joinToString("; ") { describe(it) } + ". Tell the user it's still there."
        return "Cancelled, and checked it's gone: " + hit.groupBy { ReminderMatch.key(entry(it)) }.values
            .joinToString("; ") { describe(it.first()) + (if (it.size > 1) " (${it.size} copies)" else "") }
    }

    /** Marks the reminder the user means as urgent, or takes the mark off. Found the same way as for [cancel]. */
    fun markUrgent(context: Context, what: String, on: Boolean): String {
        val list = all(context)
        return when (val p = ReminderMatch.pick(list.map { entry(it) }, what)) {
            is ReminderMatch.Pick.Hit -> setUrgent(context, p.ids.toSet(), on)
            is ReminderMatch.Pick.Several -> "NOTHING CHANGED YET: several different reminders match \"$what\". Ask the user which one, then use its # number:\n" +
                list.filter { it.id in p.ids }.joinToString("\n") { describe(it) }
            ReminderMatch.Pick.None -> "NOTHING CHANGED: no reminder matches \"$what\". Current reminders:\n" + list(context)
        }
    }

    @Synchronized
    fun setUrgent(context: Context, ids: Set<Long>, on: Boolean): String {
        save(context, all(context).map { if (it.id in ids) it.copy(urgent = on) else it })
        val now = all(context).filter { it.id in ids }
        if (now.isEmpty()) return "NOTHING CHANGED: that reminder is no longer there."
        return (if (on) "Marked urgent, so it vibrates and is spoken: " else "No longer urgent: ") + now.joinToString("; ") { describe(it) }
    }

    fun list(context: Context): String {
        val l = all(context)
        return if (l.isEmpty()) "No reminders set." else l.joinToString("\n") { describe(it) }
    }

    /** Called when a reminder fires: returns it and moves repeating ones to their next time. */
    @Synchronized
    fun fired(context: Context, id: Long): Reminder? {
        val list = all(context)
        val r = list.firstOrNull { it.id == id } ?: return null
        val next = when (r.repeat) {
            "daily" -> r.at + 86_400_000L
            "weekly" -> r.at + 7 * 86_400_000L
            "weekdays" -> {
                val c = Calendar.getInstance().apply { timeInMillis = r.at }
                do { c.add(Calendar.DAY_OF_YEAR, 1) } while (c.get(Calendar.DAY_OF_WEEK) in setOf(Calendar.SATURDAY, Calendar.SUNDAY))
                c.timeInMillis
            }
            else -> null
        }
        if (next == null) save(context, list - r)
        else {
            var n = next
            while (n < System.currentTimeMillis()) n += if (r.repeat == "weekly") 7 * 86_400_000L else 86_400_000L
            val moved = r.copy(at = n)
            save(context, list.map { if (it.id == id) moved else it })
            schedule(context, moved)
        }
        return r
    }

    fun rescheduleAll(context: Context) {
        val now = System.currentTimeMillis()
        all(context).forEach { r ->
            if (r.at < now - 60_000 && r.repeat == "none") {
                // missed while the phone was off: show it now
                schedule(context, r.copy(at = now + 5_000))
            } else schedule(context, r)
        }
    }

    private fun intent(context: Context, r: Reminder) = PendingIntent.getBroadcast(
        context, (r.id % Int.MAX_VALUE).toInt(),
        Intent(context, AutoReceiver::class.java).setAction(AutoReceiver.ACTION_REMINDER).putExtra("id", r.id),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun schedule(context: Context, r: Reminder) = Alarms.exact(context, maxOf(r.at, System.currentTimeMillis() + 2_000), intent(context, r))

    private fun unschedule(context: Context, r: Reminder) =
        context.getSystemService(AlarmManager::class.java).cancel(intent(context, r))
}

/** Exact alarms that still fire in Doze, falling back to inexact ones if the phone refuses. */
object Alarms {
    fun exact(context: Context, at: Long, pi: PendingIntent) {
        val am = context.getSystemService(AlarmManager::class.java)
        val canExact = android.os.Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
        if (canExact) runCatching { am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi); return }
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }
}
