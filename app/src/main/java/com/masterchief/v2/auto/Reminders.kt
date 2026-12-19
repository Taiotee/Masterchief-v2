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

    data class Reminder(val id: Long, val text: String, val at: Long, val repeat: String)

    private const val PREFS = "reminders"
    private val fmt get() = SimpleDateFormat("EEE d MMM HH:mm", Locale.getDefault())

    fun all(context: Context): List<Reminder> {
        val raw = context.getSharedPreferences(PREFS, 0).getString("list", "[]")
        return runCatching {
            val a = JSONArray(raw)
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                Reminder(o.getLong("id"), o.getString("text"), o.getLong("at"), o.optString("repeat", "none"))
            }
        }.getOrDefault(emptyList()).sortedBy { it.at }
    }

    private fun save(context: Context, list: List<Reminder>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("id", it.id).put("text", it.text).put("at", it.at).put("repeat", it.repeat)) }
        context.getSharedPreferences(PREFS, 0).edit().putString("list", a.toString()).apply()
    }

    fun describe(r: Reminder) = "#${r.id % 100000} ${fmt.format(Date(r.at))} — ${r.text}" + (if (r.repeat != "none") " (${r.repeat})" else "")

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

    fun add(context: Context, text: String, at: Long, repeat: String = "none"): String {
        if (at < System.currentTimeMillis() - 60_000) return "That time has already passed (${fmt.format(Date(at))}). Give a time in the future."
        val rep = repeat.lowercase().takeIf { it in setOf("daily", "weekdays", "weekly") } ?: "none"
        val r = Reminder(System.currentTimeMillis(), text.trim(), at, rep)
        save(context, all(context) + r)
        schedule(context, r)
        return "Reminder set: " + describe(r)
    }

    /**
     * Cancels reminders the way a person asks: by #number, by words in it ("the dentist one"), by its time
     * ("the 3 pm one", "tomorrow's"), or "all". When two match equally well it asks which instead of guessing.
     */
    fun cancel(context: Context, what: String): String {
        val list = all(context)
        if (list.isEmpty()) return "There are no reminders to cancel."
        val q = what.trim().removePrefix("#").lowercase()
        fun done(hit: List<Reminder>): String {
            hit.forEach { unschedule(context, it) }
            save(context, list - hit.toSet())
            return "Cancelled: " + hit.joinToString("; ") { describe(it) }
        }
        if (Regex("""^(all|every|everything)\b|\ball (of )?(my |the )?reminders\b""").containsMatchIn(q)) return done(list)
        list.filter { (it.id % 100000).toString() == q || it.id.toString() == q }.takeIf { it.isNotEmpty() }?.let { return done(it) }
        list.filter { it.text.equals(q, true) || it.text.contains(q, true) }.takeIf { it.size == 1 }?.let { return done(it) }

        val stop = setOf("the", "a", "an", "my", "to", "for", "of", "on", "at", "in", "reminder", "reminders", "one", "that", "this",
            "about", "cancel", "delete", "remove", "please", "and", "me", "remind", "i", "set")
        val words = Regex("[a-z0-9']+").findAll(q).map { it.value }.filter { it !in stop && it.length > 1 }.toList()
        // a time in the request: "3pm", "3 pm", "15:00", "3:30"
        val time = Regex("""\b(\d{1,2})(?::(\d{2}))?\s*(am|pm)?\b""").find(q)?.takeIf { it.groupValues[2].isNotEmpty() || it.groupValues[3].isNotEmpty() }
        val cal = Calendar.getInstance()
        fun score(r: Reminder): Int {
            var s = 0
            val text = r.text.lowercase()
            words.forEach { w -> if (Regex("\\b" + Regex.escape(w)).containsMatchIn(text)) s += 3 }
            cal.timeInMillis = r.at
            if (time != null) {
                var h = time.groupValues[1].toInt() % 24
                if (time.groupValues[3] == "pm" && h < 12) h += 12
                if (time.groupValues[3] == "am" && h == 12) h = 0
                val m = time.groupValues[2].toIntOrNull()
                if (cal.get(Calendar.HOUR_OF_DAY) == h && (m == null || cal.get(Calendar.MINUTE) == m)) s += 5
            }
            val today = Calendar.getInstance()
            val days = ((r.at - today.apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0) }.timeInMillis) / 86_400_000L).toInt()
            if ("today" in words && days == 0) s += 2
            if ("tomorrow" in words && days == 1) s += 2
            val day = SimpleDateFormat("EEEE", Locale.ENGLISH).format(Date(r.at)).lowercase()
            if (words.any { it == day || it == day.take(3) }) s += 2
            return s
        }
        val scored = list.map { it to score(it) }.filter { it.second > 0 }.sortedByDescending { it.second }
        if (scored.isEmpty()) return "No reminder matches \"$what\". Current reminders:\n" + list(context)
        val best = scored.first().second
        val top = scored.filter { it.second == best }.map { it.first }
        if (top.size > 1) return "Several reminders match \"$what\" — ask the user which one (or \"all\"):\n" + top.joinToString("\n") { describe(it) }
        return done(top)
    }

    fun list(context: Context): String {
        val l = all(context)
        return if (l.isEmpty()) "No reminders set." else l.joinToString("\n") { describe(it) }
    }

    /** Called when a reminder fires: returns it and moves repeating ones to their next time. */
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
