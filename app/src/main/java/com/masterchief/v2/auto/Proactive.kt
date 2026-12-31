package com.masterchief.v2.auto

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.Telephony
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.masterchief.v2.MainActivity
import com.masterchief.v2.R
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.ai.ChatMessage
import com.masterchief.v2.ai.Role
import com.masterchief.v2.conversation.Persona
import com.masterchief.v2.memory.MemoryStore
import com.masterchief.v2.phone.Capability
import com.masterchief.v2.phone.NotificationStore
import com.masterchief.v2.phone.PhoneData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Cortana speaking up by herself. Every hour, and soon after something arrives from a person or a bank,
 * she looks over the phone (unanswered messages, missed calls not returned, what's coming up, birthdays,
 * money alerts, battery, weather, what she remembers) and decides whether anything is worth a nudge.
 * She is meant to be sensitive: quiet at night and in Do Not Disturb, never repeats herself, keeps to a
 * daily budget, and learns from "Not useful".
 */
object Proactive {

    data class Nudge(val key: String, val title: String, val text: String, val category: String, val urgency: Int, val ask: String)
    data class Past(val time: Long, val key: String, val title: String, val category: String, val feedback: String)

    private const val PREFS = "proactive"
    private const val CHANNEL = "spartan_nudges"
    private val lock = Mutex()

    // ---------------------------------------------------------------- settings

    private fun p(c: Context) = c.getSharedPreferences(PREFS, 0)
    fun enabled(c: Context) = p(c).getBoolean("on", true)
    fun setEnabled(c: Context, v: Boolean) = p(c).edit().putBoolean("on", v).apply()
    /** urgent | balanced | chatty */
    fun level(c: Context) = p(c).getString("level", "balanced")!!
    fun setLevel(c: Context, v: String) = p(c).edit().putString("level", v).apply()
    fun speakUrgent(c: Context) = p(c).getBoolean("speak", false)
    fun setSpeakUrgent(c: Context, v: Boolean) = p(c).edit().putBoolean("speak", v).apply()

    fun history(c: Context): List<Past> = runCatching {
        val a = JSONArray(p(c).getString("history", "[]"))
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            Past(o.getLong("t"), o.getString("k"), o.optString("title"), o.optString("c"), o.optString("f"))
        }
    }.getOrDefault(emptyList())

    private fun saveHistory(c: Context, list: List<Past>) {
        val a = JSONArray()
        list.takeLast(120).forEach { a.put(JSONObject().put("t", it.time).put("k", it.key).put("title", it.title).put("c", it.category).put("f", it.feedback)) }
        p(c).edit().putString("history", a.toString()).apply()
    }

    fun feedback(c: Context, key: String, value: String) {
        saveHistory(c, history(c).map { if (it.key == key) it.copy(feedback = value) else it })
    }

    // ---------------------------------------------------------------- quiet & budget

    fun quietNow(c: Context): Boolean {
        val nm = c.getSystemService(NotificationManager::class.java)
        if (nm.currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL) return true
        val cal = Calendar.getInstance()
        val now = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val start = if (AutoPrefs.nightOn(c)) AutoPrefs.nightTime(c) else 23 * 60
        val end = AutoPrefs.wakeTime(c)
        return if (start > end) now >= start || now < end else now in start until end
    }

    /** Not the moment for anything that can wait. */
    fun holdNow(c: Context) = quietNow(c) || AutoPrefs.driving(c)

    private fun budget(c: Context): Pair<Int, Long> = when (level(c)) {
        "urgent" -> 4 to 30 * 60_000L
        "chatty" -> 10 to 20 * 60_000L
        else -> 6 to 45 * 60_000L
    }

    // ---------------------------------------------------------------- signals

    /** Everything worth considering right now, as plain facts. */
    suspend fun signals(c: Context): String = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val sb = StringBuilder("NOW: " + SimpleDateFormat("EEEE d MMMM yyyy, HH:mm", Locale.getDefault()).format(Date(now)))
        if (quietNow(c)) sb.append(" (QUIET HOURS / Do Not Disturb)")
        if (AutoPrefs.driving(c)) sb.append(" (USER IS DRIVING)")
        sb.append("\n\n")

        // people waiting for an answer: chat notifications still sitting in the shade
        NotificationStore.load(c)
        val items = NotificationStore.items.value
        val waiting = items.filter {
            !it.removed && now - it.time in 90 * 60_000L..48 * 3_600_000L && isPersonApp(it.pkg)
        }.groupBy { it.app + " · " + it.title }
        if (waiting.isNotEmpty()) {
            sb.append("MESSAGES STILL UNREAD IN THE SHADE (from people, 1.5h+ old):\n")
            waiting.entries.take(10).forEach { (who, l) ->
                sb.append("• $who — ${l.size} msg, oldest ${ago(now - l.minOf { it.time })}: ${l.first().text.take(140)}\n")
            }
            sb.append('\n')
        }
        // fresh things in the last 3 hours (money, deliveries, people…)
        val fresh = items.filter { now - it.time < 3 * 3_600_000L }.take(25)
        if (fresh.isNotEmpty()) {
            sb.append("NOTIFICATIONS, LAST 3 HOURS:\n")
            fresh.forEach { sb.append("• ${ago(now - it.time)} ${it.app}: ${it.title} — ${it.text.take(120)}\n") }
            sb.append('\n')
        }
        part { unreadSms(c) }?.let { sb.append(it).append('\n') }
        part { missedCalls(c) }?.let { sb.append(it).append('\n') }
        if (Capability.CALENDAR.granted(c)) part { "CALENDAR (today & tomorrow):\n" + PhoneData.calendar(c, 0, 1) + "\n" }?.let { sb.append(it).append('\n') }
        val rem = Reminders.all(c).filter { it.at - now < 6 * 3_600_000L }
        if (rem.isNotEmpty()) sb.append("REMINDERS IN THE NEXT 6 HOURS (already set — no need to nudge unless something changes):\n")
            .append(rem.joinToString("\n") { Reminders.describe(it) }).append("\n\n")
        part { birthdays(c) }?.let { sb.append(it).append('\n') }
        part { battery(c) }?.let { sb.append(it).append('\n') }
        part { com.masterchief.v2.finance.MoneySignals.text(c) }?.takeIf { it.isNotBlank() }?.let { sb.append(it).append("\n\n") }
        if (StorageAdvisor.isLow()) sb.append("STORAGE LOW: ${StorageAdvisor.summaryLine()}\n\n")
        val city = AutoPrefs.city(c)
        if (city.isNotBlank() && Calendar.getInstance().get(Calendar.HOUR_OF_DAY) in 6..17) part { cachedWeather(c, city) }?.let { sb.append(it).append("\n\n") }
        part { MemoryStore.contextFor(c, "plans appointments commitments promises deadlines family birthday health bills today") }
            ?.takeIf { it.isNotBlank() }?.let { sb.append("WHAT YOU REMEMBER ABOUT THE USER:\n").append(it.take(1500)).append("\n\n") }
        sb.toString()
    }

    private suspend fun part(block: suspend () -> String?): String? =
        withTimeoutOrNull(20_000) { runCatching { block() }.getOrNull() }?.takeIf { it.isNotBlank() }

    private val PERSON_APPS = setOf(
        "com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger", "org.thoughtcrime.securesms", "com.facebook.orca",
        "com.instagram.android", "com.google.android.apps.messaging", "com.android.mms", "com.coloros.mms", "com.oneplus.mms",
        "com.samsung.android.messaging", "com.snapchat.android", "com.discord", "com.viber.voip", "com.imo.android.imoim",
        "com.microsoft.teams", "com.Slack",
    )

    internal fun isPersonApp(pkg: String) = pkg in PERSON_APPS || pkg.contains("mms") || pkg.contains("messag")

    private fun ago(ms: Long): String = when {
        ms < 3_600_000L -> "${ms / 60_000}m ago"
        ms < 48 * 3_600_000L -> "${ms / 3_600_000L}h ago"
        else -> "${ms / 86_400_000L}d ago"
    }

    private fun unreadSms(c: Context): String? {
        if (!Capability.SMS.granted(c)) return null
        val since = System.currentTimeMillis() - 48 * 3_600_000L
        val rows = mutableListOf<String>()
        c.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI, arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
            "${Telephony.Sms.READ} = 0 AND ${Telephony.Sms.DATE} > ?", arrayOf(since.toString()), "${Telephony.Sms.DATE} DESC"
        )?.use { cur ->
            while (cur.moveToNext() && rows.size < 10) {
                rows += "• ${ago(System.currentTimeMillis() - cur.getLong(2))} ${cur.getString(0)}: ${cur.getString(1).orEmpty().take(140)}"
            }
        }
        return if (rows.isEmpty()) null else "UNREAD TEXT MESSAGES:\n" + rows.joinToString("\n") + "\n"
    }

    /** Missed calls in the last 2 days that the user hasn't called back or answered since. */
    private fun missedCalls(c: Context): String? {
        if (!Capability.CALL_LOG.granted(c)) return null
        val since = System.currentTimeMillis() - 48 * 3_600_000L
        data class Call(val number: String, val name: String?, val type: Int, val date: Long)
        val calls = mutableListOf<Call>()
        c.contentResolver.query(
            CallLog.Calls.CONTENT_URI, arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE, CallLog.Calls.DATE),
            "${CallLog.Calls.DATE} > ?", arrayOf(since.toString()), "${CallLog.Calls.DATE} ASC"
        )?.use { cur -> while (cur.moveToNext()) calls += Call(cur.getString(0).orEmpty(), cur.getString(1), cur.getInt(2), cur.getLong(3)) }
        fun norm(n: String) = n.filter { it.isDigit() }.takeLast(9)
        val unreturned = calls.filter { it.type == CallLog.Calls.MISSED_TYPE }
            .filter { m -> calls.none { o -> norm(o.number) == norm(m.number) && o.date > m.date && o.type != CallLog.Calls.MISSED_TYPE && o.type != CallLog.Calls.REJECTED_TYPE } }
            .groupBy { norm(it.number) }
        if (unreturned.isEmpty()) return null
        return "MISSED CALLS NOT RETURNED:\n" + unreturned.values.joinToString("\n") { l ->
            "• ${l.last().name ?: l.last().number} — ${l.size}× , last ${ago(System.currentTimeMillis() - l.last().date)}"
        } + "\n"
    }

    private fun birthdays(c: Context): String? {
        if (!Capability.CONTACTS.granted(c)) return null
        val md = SimpleDateFormat("MM-dd", Locale.US)
        val today = md.format(Date()); val tomorrow = md.format(Date(System.currentTimeMillis() + 86_400_000L))
        val hits = mutableListOf<String>()
        c.contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(ContactsContract.Data.DISPLAY_NAME, ContactsContract.CommonDataKinds.Event.START_DATE),
            "${ContactsContract.Data.MIMETYPE} = ? AND ${ContactsContract.CommonDataKinds.Event.TYPE} = ?",
            arrayOf(ContactsContract.CommonDataKinds.Event.CONTENT_ITEM_TYPE, ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY.toString()), null
        )?.use { cur ->
            while (cur.moveToNext()) {
                val d = cur.getString(1).orEmpty().takeLast(5)
                if (d == today) hits += "${cur.getString(0)} — TODAY"
                else if (d == tomorrow) hits += "${cur.getString(0)} — tomorrow"
            }
        }
        return if (hits.isEmpty()) null else "BIRTHDAYS: " + hits.joinToString("; ") + "\n"
    }

    private fun battery(c: Context): String? {
        val bm = c.getSystemService(BatteryManager::class.java)
        val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val charging = bm.isCharging
        return if (level in 0..25 && !charging) "BATTERY: $level% and not charging\n" else null
    }

    private suspend fun cachedWeather(c: Context, city: String): String {
        val pr = p(c)
        if (System.currentTimeMillis() - pr.getLong("wxAt", 0) < 3 * 3_600_000L) return pr.getString("wx", "").orEmpty()
        val w = Weather.today(city)
        pr.edit().putString("wx", w).putLong("wxAt", System.currentTimeMillis()).apply()
        return w
    }

    // ---------------------------------------------------------------- thinking

    suspend fun check(c: Context, trigger: String, force: Boolean = false): List<Nudge> {
        if (!force && !enabled(c)) return emptyList()
        if (!lock.tryLock()) return emptyList()
        try {
            val now = System.currentTimeMillis()
            val hist = history(c)
            val (perDay, gap) = budget(c)
            // follow-ups have their own limit, so they never hold back a missed call or a bill
            val spoken = hist.filterNot { it.key.startsWith(com.masterchief.v2.memory.FollowUps.KEY) }
            val today = spoken.filter { now - it.time < 24 * 3_600_000L && it.feedback != "asked" }
            val lastAt = spoken.maxOfOrNull { it.time } ?: 0L
            val quiet = quietNow(c)
            if (!force && today.size >= perDay) return emptyList()

            val facts = signals(c)
            val recent = hist.filter { now - it.time < 72 * 3_600_000L }
                .joinToString("\n") { "• ${ago(now - it.time)} [${it.key}] ${it.title}" + if (it.feedback.isNotBlank()) " (user: ${it.feedback})" else "" }
                .plus(com.masterchief.v2.memory.Care.said(c).filter { now - it.time < 72 * 3_600_000L }.joinToString("") { "\n• ${ago(now - it.time)} you wrote to them about: ${it.about}" })
            val dislikes = hist.filter { it.feedback == "not useful" }.groupingBy { it.category }.eachCount().filterValues { it >= 2 }.keys
            val likes = hist.filter { it.feedback == "useful" || it.feedback == "asked" }.groupingBy { it.category }.eachCount().keys
            val mode = when (level(c)) {
                "urgent" -> "ONLY things that are urgent or time-critical (urgency 3)."
                "chatty" -> "Anything genuinely helpful, including gentle suggestions."
                else -> "Things that genuinely need attention or would clearly help today; no trivia."
            }
            val answer = SpartanApp.instance.router.chat(
                Role.QUICK,
                """
                You are Cortana, the user's personal AI on their phone, deciding whether to speak up unprompted.
                Be intuitive and sensitive, like a thoughtful human assistant who knows them well:
                - Raise only what truly matters to THEM now: a person waiting on a reply (especially family or
                  repeated messages), missed calls not returned, something coming up soon (leave in time, prepare),
                  a bill/payment due or unusual bank alert, a birthday, a promise they made, rain before they go out,
                  low battery before a long day. Connect dots (e.g. a message about a meeting + nothing in the calendar).
                - Don't repeat anything in ALREADY SAID unless it has become more urgent. Don't nag about reminders
                  already set. Ignore promotions, OTP codes, app spam and routine receipts.
                - In QUIET HOURS or while DRIVING raise only urgency 3 (emergencies, a family member trying hard to reach them).
                - Mode: $mode
                ${if (dislikes.isNotEmpty()) "- The user has said these kinds are NOT useful; avoid unless urgent: ${dislikes.joinToString()}." else ""}
                ${if (likes.isNotEmpty()) "- The user values these kinds: ${likes.joinToString()}." else ""}
                - Wording: warm, brief, specific, never alarmist or preachy. Title max 6 words; text max 25 words.
                - "ask" is what the user would say to you to deal with it (e.g. "Draft a reply to Tolu saying I'll call tonight").
                Reply with ONLY a JSON array (max 3 items, most important first), or [] if nothing is worth interrupting for:
                [{"key":"stable-id like missedcall:tolu or bill:dstv-dec","title":"...","text":"...","category":"people|money|schedule|birthday|health|phone|weather|other","urgency":1-3,"ask":"..."}]
                """.trimIndent(),
                listOf(ChatMessage(true, "TRIGGER: $trigger\n\nALREADY SAID (last 72h):\n${recent.ifBlank { "nothing" }}\n\n$facts")),
            ).text
            val nudges = parse(answer)
                .filter { n -> hist.none { it.key == n.key && now - it.time < 20 * 3_600_000L } || n.urgency >= 3 && hist.none { it.key == n.key && now - it.time < 3_600_000L } }
                .filter { if (quiet || AutoPrefs.driving(c)) it.urgency >= 3 else true }
                .filter { level(c) != "urgent" || it.urgency >= 3 }
                .filter { force || it.urgency >= 3 || now - lastAt >= gap }
                .take(if (force) 3 else (perDay - today.size).coerceIn(0, 2))
            if (nudges.isNotEmpty()) {
                saveHistory(c, hist + nudges.map { Past(now, it.key, it.title, it.category, "") })
                nudges.forEach { deliver(c, it, quiet) }
            }
            p(c).edit().putLong("lastCheck", now).putString("lastCheckNote", if (nudges.isEmpty()) "nothing needed attention" else "${nudges.size} nudge(s)").apply()
            return nudges
        } finally {
            lock.unlock()
        }
    }

    fun lastCheck(c: Context): Pair<Long, String> = p(c).getLong("lastCheck", 0) to p(c).getString("lastCheckNote", "").orEmpty()

    private fun parse(text: String): List<Nudge> = runCatching {
        val start = text.indexOf('['); val end = text.lastIndexOf(']')
        if (start < 0 || end <= start) return@runCatching emptyList<Nudge>()
        val a = JSONArray(text.substring(start, end + 1))
        (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val title = o.optString("title").trim()
            if (title.isEmpty()) return@mapNotNull null
            Nudge(
                key = o.optString("key").ifBlank { title.lowercase() }.take(80),
                title = title.take(60), text = o.optString("text").trim().take(220),
                category = o.optString("category", "other"), urgency = o.optInt("urgency", 1).coerceIn(1, 3),
                ask = o.optString("ask").trim().take(200),
            )
        }
    }.getOrDefault(emptyList())

    // ---------------------------------------------------------------- delivery

    /** Something Spartan decided on by itself, without this look-over (a follow-up that is due). */
    suspend fun say(c: Context, n: Nudge) {
        saveHistory(c, history(c) + Past(System.currentTimeMillis(), n.key, n.title, n.category, ""))
        deliver(c, n, quietNow(c))
    }

    private suspend fun deliver(c: Context, n: Nudge, quiet: Boolean) {
        runCatching { SpartanApp.instance.conversation.note(Persona.CORTANA, "💡 ${n.title} — ${n.text}") }
        if (ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            val nm = c.getSystemService(NotificationManager::class.java)
            val normalCh = com.masterchief.v2.sound.Tones.channel(c, CHANNEL, "Cortana: things that need attention", NotificationManager.IMPORTANCE_DEFAULT, com.masterchief.v2.sound.Sfx.NUDGE)
            val urgentCh = com.masterchief.v2.sound.Tones.channel(c, "$CHANNEL-urgent", "Cortana: urgent", NotificationManager.IMPORTANCE_HIGH, com.masterchief.v2.sound.Sfx.REMINDER)
            val id = 40000 + (n.key.hashCode() and 0xFFFF)
            fun action(act: String, value: String, code: Int) = PendingIntent.getBroadcast(
                c, id * 4 + code,
                Intent(c, AutoReceiver::class.java).setAction(AutoReceiver.ACTION_NUDGE).putExtra("key", n.key).putExtra("value", value).putExtra("notif", id),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val ask = PendingIntent.getActivity(
                c, id,
                Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(MainActivity.EXTRA_OPEN, MainActivity.OPEN_CORTANA)
                    .putExtra(MainActivity.EXTRA_ASK, n.ask.ifBlank { "Tell me more about: ${n.title}" })
                    .putExtra(MainActivity.EXTRA_NUDGE, n.key),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val public = NotificationCompat.Builder(c, normalCh).setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle("Cortana").setContentText("Something may need your attention").build()
            nm.notify(
                id,
                NotificationCompat.Builder(c, if (n.urgency >= 3) urgentCh else normalCh)
                    .setSmallIcon(R.drawable.ic_launcher_foreground)
                    .setContentTitle("💡 ${n.title}")
                    .setContentText(n.text)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(n.text))
                    .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(public)
                    .setSilent(quiet && n.urgency < 3)
                    .setContentIntent(ask)
                    .addAction(0, if (n.ask.isNotBlank()) "Handle it" else "Tell me more", ask)
                    .addAction(0, "Done", action("done", "useful", 1))
                    .addAction(0, "Not useful", action("no", "not useful", 2))
                    .setAutoCancel(true).build()
            )
        }
        val driving = AutoPrefs.driving(c)
        // said out loud, or felt: never both
        if (n.urgency >= 3 && (driving || (speakUrgent(c) && !quiet))) Routines.say("${n.title}. ${n.text}", PocketRules.Weight.NUDGE)
        else if (!quiet && !driving) Pocket.vibrate(c)
    }

    // ---------------------------------------------------------------- scheduling

    fun schedule(c: Context) {
        val req = PeriodicWorkRequestBuilder<ProactiveWorker>(60, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
            .setInitialDelay(10, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(c).enqueueUniquePeriodicWork("proactive", ExistingPeriodicWorkPolicy.KEEP, req)
    }

    /** Something just arrived (a person, a bank, a missed call): look again in a few minutes, bursts collapse into one check. */
    fun poke(c: Context, why: String) {
        if (!enabled(c)) return
        val pr = p(c)
        if (System.currentTimeMillis() - pr.getLong("lastPoke", 0) < 15 * 60_000L) return
        pr.edit().putLong("lastPoke", System.currentTimeMillis()).apply()
        WorkManager.getInstance(c).enqueueUniqueWork(
            "proactive_poke", ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<ProactiveWorker>().setInitialDelay(4, TimeUnit.MINUTES).setInputData(workDataOf("why" to why)).build()
        )
    }

    fun checkNow(c: Context) {
        WorkManager.getInstance(c).enqueueUniqueWork(
            "proactive_now", ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<ProactiveWorker>().setInputData(workDataOf("why" to "the user asked for a check", "force" to true)).build()
        )
    }
}

class ProactiveWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val force = inputData.getBoolean("force", false)
        runCatching { com.masterchief.v2.memory.FollowUps.lookBack(applicationContext) }
        runCatching { com.masterchief.v2.memory.FollowUps.tell(applicationContext) }
        val n = runCatching { Proactive.check(applicationContext, inputData.getString("why") ?: "hourly look-over", force) }.getOrDefault(emptyList())
        if (!force && n.isEmpty()) runCatching { com.masterchief.v2.memory.Care.tick(applicationContext) }      // nothing pressing: is there anything worth a word?
        if (force && n.isEmpty()) {
            com.masterchief.v2.docs.Duplicates.notifyCleaned(applicationContext, "Cortana", "All clear — nothing needs your attention right now.")
        }
        return Result.success()
    }
}
