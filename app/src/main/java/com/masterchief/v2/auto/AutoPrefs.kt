package com.masterchief.v2.auto

import android.content.Context
import android.content.SharedPreferences

/** Settings for automations (kept on the phone). */
object AutoPrefs {
    private fun p(c: Context): SharedPreferences = c.getSharedPreferences("automation", 0)

    fun city(c: Context) = p(c).getString("city", "").orEmpty()
    fun setCity(c: Context, v: String) = p(c).edit().putString("city", v.trim()).apply()

    fun briefingOn(c: Context) = p(c).getBoolean("briefing", true)
    fun setBriefingOn(c: Context, v: Boolean) = p(c).edit().putBoolean("briefing", v).apply()
    /** Until the user chooses: read aloud, unless a scheduled job of their own already reads them a briefing. */
    fun briefingSpeak(c: Context) = if (p(c).contains("briefingSpeak")) p(c).getBoolean("briefingSpeak", true) else !ownBriefing(c)
    fun ownBriefing(c: Context) = runCatching {
        com.masterchief.v2.skills.Skills.all(c).any { it.approved && it.time != null && it.date == null && com.masterchief.v2.skills.SkillRules.isBriefing(it.name, it.steps) && com.masterchief.v2.skills.SkillRules.aloud(it.name, it.steps) }
    }.getOrDefault(false)

    /** How the last briefing was given: read aloud, or why not. */
    fun readOut(c: Context) = p(c).getString("readOut", "").orEmpty()
    fun setReadOut(c: Context, v: String) = p(c).edit().putString("readOut", java.text.SimpleDateFormat("EEE HH:mm", java.util.Locale.getDefault()).format(java.util.Date()) + ": " + v).apply()
    fun setBriefingSpeak(c: Context, v: Boolean) = p(c).edit().putBoolean("briefingSpeak", v).apply()
    fun briefingEmail(c: Context) = p(c).getBoolean("briefingEmail", false)
    fun setBriefingEmail(c: Context, v: Boolean) = p(c).edit().putBoolean("briefingEmail", v).apply()

    /** Minutes after midnight. */
    fun wakeTime(c: Context) = p(c).getInt("wake", 7 * 60)
    fun setWakeTime(c: Context, v: Int) = p(c).edit().putInt("wake", v).apply()
    fun nightTime(c: Context) = p(c).getInt("night", 23 * 60)
    fun setNightTime(c: Context, v: Int) = p(c).edit().putInt("night", v).apply()
    fun nightOn(c: Context) = p(c).getBoolean("nightOn", false)
    fun setNightOn(c: Context, v: Boolean) = p(c).edit().putBoolean("nightOn", v).apply()

    fun tidyOn(c: Context) = p(c).getBoolean("tidy", true)
    fun setTidyOn(c: Context, v: Boolean) = p(c).edit().putBoolean("tidy", v).apply()
    fun muted(c: Context): Set<String> = p(c).getStringSet("muted", emptySet())!!.toSet()
    fun setMuted(c: Context, v: Set<String>) = p(c).edit().putStringSet("muted", v).apply()

    fun smartReminders(c: Context) = p(c).getBoolean("smartReminders", true)
    fun setSmartReminders(c: Context, v: Boolean) = p(c).edit().putBoolean("smartReminders", v).apply()

    fun driving(c: Context) = p(c).getBoolean("driving", false)
    fun setDriving(c: Context, v: Boolean) = p(c).edit().putBoolean("driving", v).apply()

    fun lastBriefing(c: Context) = p(c).getString("lastBriefing", "").orEmpty()
    fun setLastBriefing(c: Context, v: String) = p(c).edit().putString("lastBriefing", v).putLong("lastBriefingAt", System.currentTimeMillis()).apply()
    fun lastBriefingAt(c: Context) = p(c).getLong("lastBriefingAt", 0)

    fun hhmm(min: Int) = "%02d:%02d".format(min / 60, min % 60)
}
