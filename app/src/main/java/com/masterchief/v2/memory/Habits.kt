package com.masterchief.v2.memory

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Process
import java.util.Calendar

/** Phone and music habits, worked out on the phone from usage access and what's been playing. */
object Habits {

    fun usageGranted(context: Context): Boolean {
        val ops = context.getSystemService(AppOpsManager::class.java)
        return ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName) == AppOpsManager.MODE_ALLOWED
    }

    private fun label(context: Context, pkg: String): String = runCatching {
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg.substringAfterLast('.'))

    private fun part(hour: Int) = when (hour) { in 5..11 -> "morning"; in 12..16 -> "afternoon"; in 17..21 -> "evening"; else -> "late night" }

    private fun hm(minutes: Int) = "%d:%02d".format(minutes / 60 % 24, minutes % 60)

    fun apps(context: Context, days: Int): String {
        if (!usageGranted(context)) return "NO ACCESS: Usage access is off. Tell the user to enable it in Spartan OS → Systems → Permissions & startup → Phone Access → App usage."
        val usm = context.getSystemService(UsageStatsManager::class.java)
        val end = System.currentTimeMillis()
        val start = end - days * 86_400_000L
        val events = usm.queryEvents(start, end)
        val e = UsageEvents.Event()
        val open = HashMap<String, Long>()
        val total = HashMap<String, Long>()
        val byPart = HashMap<String, HashMap<String, Long>>()
        val firstUse = HashMap<Int, Int>() // day-of-year -> minute of day
        val lastUse = HashMap<Int, Int>()
        val cal = Calendar.getInstance()
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            if (e.packageName == context.packageName) continue
            when (e.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> {
                    open[e.packageName] = e.timeStamp
                    cal.timeInMillis = e.timeStamp
                    val day = cal.get(Calendar.DAY_OF_YEAR)
                    val min = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
                    // the "day" starts at 4am, so late nights count with the evening before
                    val d = if (min < 240) day - 1 else day
                    val m = if (min < 240) min + 1440 else min
                    if (m >= 240 + 60) firstUse[d] = minOf(firstUse[d] ?: Int.MAX_VALUE, m)
                    lastUse[d] = maxOf(lastUse[d] ?: 0, m)
                }
                UsageEvents.Event.ACTIVITY_PAUSED -> {
                    val s = open.remove(e.packageName) ?: continue
                    val dur = (e.timeStamp - s).coerceIn(0, 3 * 3_600_000L)
                    total[e.packageName] = (total[e.packageName] ?: 0) + dur
                    cal.timeInMillis = s
                    val p = part(cal.get(Calendar.HOUR_OF_DAY))
                    byPart.getOrPut(e.packageName) { HashMap() }.let { it[p] = (it[p] ?: 0) + dur }
                }
            }
        }
        if (total.isEmpty()) return "No app usage recorded in the last $days days."
        val sb = StringBuilder("APP HABITS (last $days days):\n")
        total.entries.sortedByDescending { it.value }.take(15).forEach { (pkg, ms) ->
            val perDay = ms / days / 60_000
            val when_ = byPart[pkg]?.maxByOrNull { it.value }?.key ?: ""
            sb.append("- ${label(context, pkg)}: ~${perDay} min/day, mostly $when_\n")
        }
        val totalPerDay = total.values.sum() / days / 60_000
        sb.append("Screen time ≈ ${totalPerDay / 60}h ${totalPerDay % 60}m per day.\n")
        if (firstUse.size >= 3) sb.append("Usually first picks up the phone around ${hm(firstUse.values.sorted()[firstUse.size / 2])}")
        if (lastUse.size >= 3) sb.append(", last use around ${hm(lastUse.values.sorted()[lastUse.size / 2])} (a rough guide to waking and sleep times).")
        return sb.toString().trim()
    }

    fun music(context: Context, days: Int): String {
        val plays = MemoryStore.plays(context, System.currentTimeMillis() - days * 86_400_000L)
        if (plays.isEmpty()) return "No music logged yet in the last $days days (Spartan OS logs what plays in Spotify, YouTube Music, Boomplay, Audiomack etc. while Notification access is on)."
        val sb = StringBuilder("MUSIC HABITS (last $days days, ${plays.size} plays):\n")
        val artists = plays.filter { it.artist.isNotBlank() }.groupingBy { it.artist }.eachCount().entries.sortedByDescending { it.value }.take(12)
        if (artists.isNotEmpty()) sb.append("Top artists: ").append(artists.joinToString(", ") { "${it.key} (${it.value})" }).append('\n')
        val songs = plays.groupingBy { "${it.title} — ${it.artist}" }.eachCount().entries.sortedByDescending { it.value }.take(10)
        sb.append("Most played: ").append(songs.joinToString("; ") { "${it.key} (${it.value})" }).append('\n')
        val cal = Calendar.getInstance()
        val parts = plays.groupingBy { cal.timeInMillis = it.time; part(cal.get(Calendar.HOUR_OF_DAY)) }.eachCount()
        sb.append("Listens mostly in the ").append(parts.maxByOrNull { it.value }?.key ?: "day")
        sb.append(" · apps: ").append(plays.groupingBy { it.app }.eachCount().entries.sortedByDescending { it.value }.joinToString(", ") { it.key }).append('\n')
        sb.append("Recent: ").append(plays.take(8).joinToString("; ") { "${it.title} — ${it.artist}" })
        return sb.toString()
    }
}
