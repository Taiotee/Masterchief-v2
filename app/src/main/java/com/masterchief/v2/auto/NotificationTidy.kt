package com.masterchief.v2.auto

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.masterchief.v2.R
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.ai.ChatMessage
import com.masterchief.v2.ai.Role
import com.masterchief.v2.phone.EmailWatch
import com.masterchief.v2.phone.NotificationItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale

/**
 * Keeps the notification shade tidy (quiets muted apps into a digest, removes exact repeats),
 * reads messages aloud in Drive mode, and spots dates in messages to suggest reminders.
 */
object NotificationTidy {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val recent = Collections.synchronizedMap(LinkedHashMap<String, Pair<String, Long>>())
    private val spotted = Collections.synchronizedSet(LinkedHashSet<String>())
    private const val PREFS = "notif_digest"

    @Volatile var listener: NotificationListenerService? = null

    /** True while Android has Spartan's notification listener connected (tidying only works then). */
    fun connected() = listener != null

    /**
     * ColorOS sometimes leaves the notification listener unbound after an app update or a background kill,
     * which silently stops tidying. Ask Android to reconnect it whenever access is granted but it isn't bound.
     */
    fun ensureListener(c: Context) {
        if (listener != null || !com.masterchief.v2.phone.Capability.NOTIFICATIONS.granted(c)) return
        runCatching {
            NotificationListenerService.requestRebind(
                android.content.ComponentName(c, com.masterchief.v2.phone.SpartanNotificationListener::class.java)
            )
        }
    }

    /** One notification tidied away by the manager (counts toward "Tidied today"). */
    fun countOne(c: Context) = counted(c)

    private fun counted(c: Context) {
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val p = c.getSharedPreferences(PREFS, 0)
        val n = if (p.getString("tidyDay", "") == day) p.getInt("tidyCount", 0) + 1 else 1
        p.edit().putString("tidyDay", day).putInt("tidyCount", n).putLong("tidyLast", System.currentTimeMillis()).apply()
    }

    /** How many notifications were tidied away today, and when the last one was. */
    fun tidiedToday(c: Context): Pair<Int, Long> {
        val p = c.getSharedPreferences(PREFS, 0)
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        return (if (p.getString("tidyDay", "") == day) p.getInt("tidyCount", 0) else 0) to p.getLong("tidyLast", 0)
    }

    fun onPosted(service: NotificationListenerService, sbn: StatusBarNotification, item: NotificationItem) {
        val ctx = service.applicationContext
        runCatching { com.masterchief.v2.finance.Ledger.onNotification(ctx, item.pkg, item.app, item.title, item.text, item.time) }
        val n = sbn.notification
        runCatching { com.masterchief.v2.extras.CallAnnouncer.onNotification(ctx, item, n.category) }
        runCatching { com.masterchief.v2.extras.ScamShield.onNotification(ctx, item) }
        val untouchable = !sbn.isClearable || n.category in setOf(Notification.CATEGORY_CALL, Notification.CATEGORY_ALARM, Notification.CATEGORY_NAVIGATION)

        if (AutoPrefs.tidyOn(ctx) && !untouchable) {
            if (item.pkg in AutoPrefs.muted(ctx)) {
                addDigest(ctx, item)
                runCatching { service.cancelNotification(sbn.key) }
                runCatching { counted(ctx) }
                return
            }
            val sig = item.pkg + "|" + item.title + "|" + item.text
            val prev = recent[sig]
            val now = System.currentTimeMillis()
            if (prev != null && prev.first != sbn.key && now - prev.second < 30 * 60_000L) {
                runCatching { service.cancelNotification(sbn.key) }   // an exact repeat of one already showing
                runCatching { counted(ctx) }
                return
            }
            recent[sig] = sbn.key to now
            if (recent.size > 300) synchronized(recent) { recent.keys.iterator().let { it.next(); it.remove() } }
        }

        runCatching { NotifManager.onPosted(service, sbn) }
        runCatching { Incoming.onPosted(service, sbn) }

        if (AutoPrefs.driving(ctx) && item.canReply) {
            scope.launch { Routines.say("Message from ${item.title} on ${item.app}. ${item.text.take(220)}") }
        }
        if (AutoPrefs.smartReminders(ctx)) spot(ctx, item)
        val blob = (item.title + " " + item.text).lowercase()
        if (item.canReply || item.pkg.contains("mms") || item.pkg.contains("messag") || item.pkg.contains("dialer") || item.pkg.contains("telecom") ||
            Regex("missed call|debit|credit|overdue|due |payment|declined|urgent|asap|emergency|call me").containsMatchIn(blob)
        ) Proactive.poke(ctx, "${item.app}: ${item.title}")
    }

    // ---------------------------------------------------------------- tools

    fun clear(context: Context, app: String?, keepImportant: Boolean = false): String {
        val l = listener ?: return "NO ACCESS: notification access is off (Systems → Permissions & startup → Phone Access)."
        if (keepImportant && app.isNullOrBlank()) {
            val gone = NotifManager.sweep(l, ageRules = true, everythingUnimportant = true)
            val kept = NotifManager.snapshot(l)
            return (if (gone.isEmpty()) "Nothing unimportant to clear." else "Cleared ${gone.size} unimportant notifications (they're in the digest).") +
                (if (kept.isEmpty()) "" else " Kept ${kept.size}: " + kept.take(8).joinToString("; ") { "${it.app}: ${it.title.take(40)} [${it.level.label}]" })
        }
        val active = l.activeNotifications.orEmpty().filter { it.isClearable && it.packageName != context.packageName }
        val target = if (app.isNullOrBlank()) active else {
            val pkg = com.masterchief.v2.phone.Apps.find(context, app)?.pkg
            active.filter { it.packageName == pkg || it.packageName.contains(app, true) }
        }
        if (target.isEmpty()) return "No notifications to clear" + (app?.let { " from $it" } ?: "") + "."
        target.forEach { sbn ->
            runCatching { l.cancelNotification(sbn.key) }
            runCatching {
                val e = sbn.notification.extras
                record(context, NotifManager.appLabel(context, sbn.packageName), e.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty(),
                    e.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty(), sbn.postTime, "cleared on request")
            }
        }
        return "Cleared ${target.size} notifications" + (app?.let { " from $it" } ?: "") + "."
    }

    fun mute(context: Context, app: String, on: Boolean): String {
        val a = com.masterchief.v2.phone.Apps.find(context, app) ?: return "No installed app called \"$app\"."
        val set = AutoPrefs.muted(context).toMutableSet()
        if (on) set += a.pkg else set -= a.pkg
        AutoPrefs.setMuted(context, set)
        if (on && !AutoPrefs.tidyOn(context)) AutoPrefs.setTidyOn(context, true)
        return if (on) "${a.label} notifications will be quietly collected into your digest instead of buzzing." else "${a.label} notifications are back to normal."
    }

    fun mutedLabels(context: Context): List<String> {
        val all = com.masterchief.v2.phone.Apps.all(context).associate { it.pkg to it.label }
        return AutoPrefs.muted(context).map { all[it] ?: it }
    }

    private fun addDigest(context: Context, item: NotificationItem) = record(context, item.app, item.title, item.text, item.time, "muted")

    /** Keeps a copy of a quieted, bundled or cleared notification in the digest, with why. */
    @Synchronized
    fun record(context: Context, app: String, title: String, text: String, time: Long, why: String) {
        val p = context.getSharedPreferences(PREFS, 0)
        val a = runCatching { JSONArray(p.getString("list", "[]")) }.getOrDefault(JSONArray())
        fun clean(s: String) = s.replace('|', '/').replace('\n', ' ')
        a.put("$time|${clean(app)}|${clean(title).take(80)}|${clean(text).take(160)}|${clean(why).take(90)}")
        while (a.length() > 400) a.remove(0)
        p.edit().putString("list", a.toString()).apply()
    }

    /** Quieted, bundled and cleared notifications from the last [hours] hours, grouped by app. */
    fun digest(context: Context, hours: Int): String {
        val since = System.currentTimeMillis() - hours * 3_600_000L
        val a = runCatching { JSONArray(context.getSharedPreferences(PREFS, 0).getString("list", "[]")) }.getOrDefault(JSONArray())
        val rows = (0 until a.length()).map { a.getString(it).split('|', limit = 5) }.filter { (it[0].toLongOrNull() ?: 0) >= since }
        if (rows.isEmpty()) return ""
        val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        return rows.groupBy { it.getOrElse(1) { "?" } }.entries.joinToString("\n") { (app, l) ->
            val whys = l.mapNotNull { it.getOrNull(4)?.substringBefore(" · ") }.groupingBy { it }.eachCount().entries.joinToString(", ") { "${it.value} ${it.key}" }
            "$app (${l.size}${if (whys.isBlank()) "" else ": $whys"}): " + l.takeLast(4).joinToString(" · ") { "${fmt.format(Date(it[0].toLong()))} ${it.getOrElse(2) { "" }}: ${it.getOrElse(3) { "" }}" }
        }
    }

    // ---------------------------------------------------------------- smart reminders

    private val TIMEY = Regex(
        """\b(tomorrow|today|tonight|monday|tuesday|wednesday|thursday|friday|saturday|sunday|next week|deadline|due|appointment|meeting|interview|o'?clock|\d{1,2}(:\d{2})?\s?(am|pm))\b""",
        RegexOption.IGNORE_CASE
    )

    private fun spot(context: Context, item: NotificationItem) {
        val chatty = item.canReply || EmailWatch.isEmailApp(item.pkg) || item.pkg.contains("mms") || item.pkg.contains("messaging") || item.pkg.contains("sms")
        if (!chatty || !TIMEY.containsMatchIn(item.title + " " + item.text)) return
        if (!spotted.add(item.pkg + item.title + item.text.take(100))) return
        if (spotted.size > 300) synchronized(spotted) { spotted.iterator().let { it.next(); it.remove() } }
        scope.launch {
            val now = SimpleDateFormat("EEEE yyyy-MM-dd HH:mm", Locale.US).format(Date())
            val answer = runCatching {
                SpartanApp.instance.router.chat(
                    Role.QUICK,
                    """
                    Now is $now. Does this message mention something the user must do or attend at a specific time
                    (a meeting, appointment, call, deadline, payment due, pick-up)? If yes, answer exactly:
                    REMIND|<short reminder text, max 10 words>|<yyyy-MM-dd HH:mm to remind them: about 1 hour before a timed event, 09:00 on the day for a deadline>
                    Otherwise answer exactly: NONE
                    """.trimIndent(),
                    listOf(ChatMessage(true, "From: ${item.title} (${item.app})\n${item.text}")),
                ).text.trim()
            }.getOrNull() ?: return@launch
            val parts = answer.lineSequence().firstOrNull { it.startsWith("REMIND") }?.split('|') ?: return@launch
            if (parts.size < 3) return@launch
            val at = Reminders.parseWhen(parts[2]) ?: return@launch
            if (at < System.currentTimeMillis()) return@launch
            suggest(context, parts[1].trim(), at, item)
        }
    }

    private fun suggest(context: Context, text: String, at: Long, item: NotificationItem) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = context.getSystemService(NotificationManager::class.java)
        val ch = com.masterchief.v2.sound.Tones.channel(context, "spartan_suggest", "Reminder suggestions", NotificationManager.IMPORTANCE_DEFAULT, com.masterchief.v2.sound.Sfx.NUDGE)
        val id = (at / 1000 % 100000).toInt() + 20000
        val add = PendingIntent.getBroadcast(
            context, id,
            Intent(context, AutoReceiver::class.java).setAction(AutoReceiver.ACTION_ADD_SUGGESTED)
                .putExtra("text", text).putExtra("at", at).putExtra("notif", id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val whenText = SimpleDateFormat("EEE d MMM HH:mm", Locale.getDefault()).format(Date(at))
        nm.notify(
            id,
            NotificationCompat.Builder(context, ch)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle("Set a reminder? · $whenText")
                .setContentText("$text — from ${item.title} (${item.app})")
                .addAction(0, "Add reminder", add)
                .setAutoCancel(true).build()
        )
    }
}
