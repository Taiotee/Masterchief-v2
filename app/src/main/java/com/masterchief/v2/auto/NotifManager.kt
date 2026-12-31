package com.masterchief.v2.auto

import android.Manifest
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.PowerManager
import android.provider.ContactsContract
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.masterchief.v2.R
import com.masterchief.v2.phone.EmailWatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The smart notification manager. Every notification gets a priority (Critical, High, Normal, Low) from who it's
 * from, what it says, what kind it is and what the user usually does with that app. Low-value ones are cleared
 * by age, and when the shade passes a size limit the least important go first; important ones are kept even if
 * that means staying over the limit. Busy apps are bundled into one line, expired things (used codes, delivered
 * parcels) are removed, and apps that only make noise are pointed out. Everything cleared goes to the digest.
 * Runs only on the phone; nothing here is sent anywhere.
 */
object NotifManager {

    enum class Level(val label: String) { CRITICAL("Critical"), HIGH("High"), NORMAL("Normal"), LOW("Low") }
    enum class Kind { CODE, EXPIRED, OTHER }

    data class Info(
        val key: String, val pkg: String, val app: String, val title: String, val text: String, val time: Long,
        val level: Level, val kind: Kind, val person: Boolean, val why: String,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var loop: Job? = null
    @Volatile private var overflowQueued = false
    private const val BUNDLE_TAG = "spartan_bundle"
    private const val FRESH_MS = 2 * 60_000L

    // ------------------------------------------------------------------ settings

    private fun p(c: Context) = c.getSharedPreferences("notif_manager", 0)

    fun clearOn(c: Context) = p(c).getBoolean("clear", true)
    fun setClearOn(c: Context, v: Boolean) = p(c).edit().putBoolean("clear", v).apply()
    fun bundleOn(c: Context) = p(c).getBoolean("bundle", true)
    fun setBundleOn(c: Context, v: Boolean) = p(c).edit().putBoolean("bundle", v).apply()
    fun adviseOn(c: Context) = p(c).getBoolean("advise", true)
    fun setAdviseOn(c: Context, v: Boolean) = p(c).edit().putBoolean("advise", v).apply()

    fun maxTotal(c: Context) = p(c).getInt("max", 15)
    fun setMaxTotal(c: Context, v: Int) = p(c).edit().putInt("max", v).apply()
    fun maxPerApp(c: Context) = p(c).getInt("perApp", 5)
    fun setMaxPerApp(c: Context, v: Int) = p(c).edit().putInt("perApp", v).apply()
    fun lowHours(c: Context) = p(c).getInt("lowH", 2)
    fun setLowHours(c: Context, v: Int) = p(c).edit().putInt("lowH", v).apply()
    fun normalHours(c: Context) = p(c).getInt("normalH", 6)
    fun setNormalHours(c: Context, v: Int) = p(c).edit().putInt("normalH", v).apply()
    /** Unopened messages from people move to the digest after this many hours; 0 = never. */
    fun peopleHours(c: Context) = p(c).getInt("peopleH", 24)
    fun setPeopleHours(c: Context, v: Int) = p(c).edit().putInt("peopleH", v).apply()

    /** People or apps the user added as VIPs (always Critical). */
    fun vips(c: Context): Set<String> = p(c).getStringSet("vip", emptySet())!!.toSet()
    /** Learned VIPs the user removed — never re-learned. */
    fun notVips(c: Context): Set<String> = p(c).getStringSet("notVip", emptySet())!!.toSet()
    /** People whose notifications always count as Low. */
    fun blocked(c: Context): Set<String> = p(c).getStringSet("blocked", emptySet())!!.toSet()
    /** Apps (package names) that are never cleared or bundled. */
    fun keepApps(c: Context): Set<String> = p(c).getStringSet("keepApps", emptySet())!!.toSet()
    fun setKeepApps(c: Context, v: Set<String>) = p(c).edit().putStringSet("keepApps", v).apply()

    private fun putSet(c: Context, k: String, v: Set<String>) = p(c).edit().putStringSet(k, v).apply()
    private fun norm(s: String) = s.trim().lowercase(Locale.getDefault()).replace(Regex("\\s+"), " ")

    // ------------------------------------------------------------------ learning (kept in one small file)

    private var stats: JSONObject? = null
    private var statsSaved = 0L
    private val lock = Any()

    private fun stats(c: Context): JSONObject = synchronized(lock) {
        stats ?: runCatching { JSONObject(File(c.filesDir, "notif_learn.json").readText()) }.getOrDefault(JSONObject()).also {
            if (!it.has("apps")) it.put("apps", JSONObject())
            if (!it.has("who")) it.put("who", JSONObject())
            if (!it.has("week")) it.put("week", System.currentTimeMillis())
            stats = it
        }
    }

    private fun saveStats(c: Context, force: Boolean = false) {
        synchronized(lock) {
            val now = System.currentTimeMillis()
            if (!force && now - statsSaved < 30_000) return
            statsSaved = now
            runCatching { File(c.filesDir, "notif_learn.json").writeText(stats(c).toString()) }
        }
    }

    private fun app(c: Context, pkg: String): JSONObject = synchronized(lock) {
        val apps = stats(c).getJSONObject("apps")
        apps.optJSONObject(pkg) ?: JSONObject().also { apps.put(pkg, it) }
    }

    private fun bump(o: JSONObject, k: String, by: Int = 1) = o.put(k, o.optInt(k) + by)

    /** How the user treats an app: opened vs swiped away (recent habits weigh more). */
    private fun habit(c: Context, pkg: String): Pair<Int, Int> = synchronized(lock) { app(c, pkg).let { it.optInt("o") to it.optInt("d") } }

    private fun senderKey(pkg: String, title: String) = pkg + "|" + norm(title).take(60)

    /** Learned VIP score for a sender: grows each time their notification is opened, fades ~3% a day. */
    private fun senderScore(c: Context, key: String): Double = synchronized(lock) {
        val o = stats(c).getJSONObject("who").optJSONObject(key) ?: return 0.0
        val days = (System.currentTimeMillis() - o.optLong("t")) / 86_400_000.0
        o.optDouble("s", 0.0) * Math.pow(0.97, days)
    }

    // ------------------------------------------------------------------ starred contacts (VIPs from day one)

    @Volatile private var starredCache: Set<String> = emptySet()
    @Volatile private var starredAt = 0L

    private fun starred(c: Context): Set<String> {
        if (System.currentTimeMillis() - starredAt < 6 * 3_600_000L) return starredCache
        starredAt = System.currentTimeMillis()
        if (ContextCompat.checkSelfPermission(c, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return starredCache
        starredCache = runCatching {
            c.contentResolver.query(
                ContactsContract.Contacts.CONTENT_URI, arrayOf(ContactsContract.Contacts.DISPLAY_NAME),
                ContactsContract.Contacts.STARRED + "=1", null, null
            )?.use { cur -> buildSet { while (cur.moveToNext()) cur.getString(0)?.let { if (it.isNotBlank()) add(norm(it)) } } } ?: emptySet()
        }.getOrDefault(starredCache)
        return starredCache
    }

    private fun mentions(hay: String, name: String): Boolean =
        name.length >= 2 && Regex("(^|[^\\p{L}\\p{N}])" + Regex.escape(name) + "($|[^\\p{L}\\p{N}])").containsMatchIn(hay)

    /** Why this sender/app is a VIP, or null. Manual entries first, then starred contacts, then learned senders. */
    fun vipReason(c: Context, pkg: String, app: String, title: String): String? {
        val t = norm(title)
        val a = norm(app)
        vips(c).firstOrNull { v -> v == pkg || v == a || mentions(t, v) }?.let { return "you added \"$it\"" }
        if (t.isBlank()) return null
        val not = notVips(c)
        starred(c).firstOrNull { s -> s !in not && (t == s || mentions(t, s)) }?.let { return "starred contact" }
        val key = senderKey(pkg, title)
        if (norm(title) !in not && senderScore(c, key) >= 3.0) return "you always open their messages"
        return null
    }

    /** Learned VIPs (name, app) the user hasn't removed — strongest first. */
    fun learnedVips(c: Context): List<Pair<String, String>> = synchronized(lock) {
        val who = stats(c).getJSONObject("who")
        val not = notVips(c)
        who.keys().asSequence().mapNotNull { k ->
            val s = senderScore(c, k)
            val name = who.getJSONObject(k).optString("n")
            if (s < 3.0 || name.isBlank() || norm(name) in not) null else Triple(name, k.substringBefore('|'), s)
        }.sortedByDescending { it.third }.distinctBy { norm(it.first) }.take(30).map { it.first to labelOf(c, it.second) }.toList()
    } + starred(c).filter { it !in notVips(c) }.map { it.replaceFirstChar { ch -> ch.titlecase() } to "starred contact" }

    private fun labelOf(c: Context, pkg: String) = runCatching {
        c.packageManager.getApplicationLabel(c.packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg.substringAfterLast('.'))

    // ------------------------------------------------------------------ ranking

    private val CRITICAL_CATS = setOf(
        Notification.CATEGORY_CALL, Notification.CATEGORY_ALARM, Notification.CATEGORY_REMINDER, Notification.CATEGORY_EVENT,
        Notification.CATEGORY_NAVIGATION, Notification.CATEGORY_STOPWATCH, "missed_call",
    )
    private val LOW_CATS = setOf(Notification.CATEGORY_PROMO, Notification.CATEGORY_SOCIAL, Notification.CATEGORY_RECOMMENDATION)

    private val CODE = Regex("""\b(otp|code|verification|verify|one[- ]time|passcode|pin|2fa|login code|security code)\b""")
    private val DIGITS = Regex("""(?<![\d,.])\d{4,8}(?![\d,.])""")
    private val EXPIRED = Regex(
        """\b(has been delivered|was delivered|delivered today|delivered to|package delivered|order delivered|has arrived|driver (has )?arrived|is here|""" +
            """(ride|trip) (is )?(complete|completed|ended)|download (is )?complete|downloaded successfully|download finished|""" +
            """(backup|upload|sync) (is )?complete|successfully (installed|updated|backed up|uploaded)|app updated|updates? installed)\b"""
    )
    private val MISSED = Regex("""\bmissed (voice |video )?call""")
    private val MONEY = Regex(
        """\b(debit(ed)?|credit(ed)?|transaction|txn|payment (received|sent|failed|declined|due)|transfer(red)?|declined|withdrawal|deposit|""" +
            """acct|account (balance|ending)|card ending|balance|overdue|insufficient|fraud|suspicious (sign[- ]in|login|activity)|security alert)\b"""
    )
    private val PROMO = Regex(
        """(\d+\s?% off|\bsale\b|\bdeals?\b|\boffers?\b|\bdiscount|\bcoupons?\b|\bpromo|\bvoucher|free (shipping|delivery)|limited time|don'?t miss|""" +
            """\bliked your|\blikes your|reacted to|started following|followed you|new followers?|recommended for you|you might like|\btrending\b|""" +
            """watch now|new episode|daily (reward|bonus)|claim (your|now)|\bspin\b|last chance|flash|cashback|\bgiveaway\b|\bshop now)""",
        RegexOption.IGNORE_CASE
    )
    private val MSG_PKGS = Regex("""whatsapp|telegram|messag|\bmms\b|\.sms|signal|messenger|viber|imo|wechat|line\.android|discord|snapchat""")

    /** What [Incoming] needs to know to choose a buzz. */
    internal class Looks(val promo: Boolean, val money: Boolean, val blocked: Boolean, val vip: Boolean)
    internal fun looks(c: Context, pkg: String, title: String, all: String, category: String?): Looks = all.lowercase(Locale.getDefault()).let { blob ->
        Looks(category in LOW_CATS || PROMO.containsMatchIn(blob), MONEY.containsMatchIn(blob), blocked(c).any { mentions(norm(title), it) },
            vipReason(c, pkg, labelOf(c, pkg), title) != null)
    }

    /** Ranks one notification. Returns null for ones that can never be touched (ongoing, not clearable). */
    fun rank(c: Context, sbn: StatusBarNotification): Info? {
        if (!sbn.isClearable || sbn.isOngoing) return null
        val n = sbn.notification
        val e = n.extras
        val title = e.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (e.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: e.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
        val pkg = sbn.packageName
        val app = labelOf(c, pkg)
        val blob = (title + " " + text).lowercase(Locale.getDefault())
        val cat = n.category
        fun mk(l: Level, why: String, kind: Kind = Kind.OTHER, person: Boolean = false) =
            Info(sbn.key, pkg, app, title, text, sbn.postTime, l, kind, person, why)

        if (pkg in keepApps(c)) return mk(Level.CRITICAL, "on your never-clear list")
        vipReason(c, pkg, app, title)?.let { return mk(Level.CRITICAL, "VIP — $it") }
        if (cat in CRITICAL_CATS) return mk(Level.CRITICAL, "calls, alarms and reminders are protected")
        if (MISSED.containsMatchIn(blob) || pkg.contains("dialer") || pkg.contains("telecom") || pkg.contains("incallui")) return mk(Level.CRITICAL, "missed call")
        if (pkg.contains("calendar") || pkg.contains("deskclock") || pkg.endsWith(".clock")) return mk(Level.CRITICAL, "calendar or clock")
        if (CODE.containsMatchIn(blob) && DIGITS.containsMatchIn(blob)) return mk(Level.NORMAL, "one-time code", Kind.CODE)
        val promo = cat in LOW_CATS || PROMO.containsMatchIn(blob)
        if (MONEY.containsMatchIn(blob) && !promo) return mk(Level.CRITICAL, "money or account alert")
        val blockedHit = blocked(c).any { mentions(norm(title), it) }

        val messaging = cat == Notification.CATEGORY_MESSAGE || MSG_PKGS.containsMatchIn(pkg) ||
            n.actions.orEmpty().any { a -> a.remoteInputs?.isNotEmpty() == true }
        val group = e.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION) || e.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE) != null
        val email = EmailWatch.isEmailApp(pkg)
        if (blockedHit) return mk(Level.LOW, "you said never let them through")
        if (!promo && EXPIRED.containsMatchIn(blob) && !messaging) return mk(Level.NORMAL, "already done", Kind.EXPIRED)

        var level: Level
        var why: String
        var person = false
        when {
            messaging && !group && !email && !promo -> { level = Level.HIGH; why = "a message from a person"; person = true }
            messaging && group -> { level = Level.NORMAL; why = "group chat" }
            email -> { level = Level.NORMAL; why = "email" }
            promo -> { level = Level.LOW; why = "promotion or social noise" }
            else -> { level = Level.NORMAL; why = "ordinary app notification" }
        }
        // what the user usually does with this app
        val (opened, swiped) = habit(c, pkg)
        val seen = opened + swiped
        if (!person && seen >= 8 && opened * 10 < seen) { level = Level.LOW; why += "; you almost always swipe these away" }
        else if (seen >= 5 && opened * 10 >= seen * 6 && level != Level.HIGH) {
            level = if (level == Level.LOW) Level.NORMAL else Level.HIGH
            why += "; you usually open these"
        }
        return mk(level, why, person = person)
    }

    // ------------------------------------------------------------------ events from the listener

    fun onPosted(service: NotificationListenerService, sbn: StatusBarNotification) {
        val c = service.applicationContext
        if (sbn.packageName == c.packageName) return
        val info = rank(c, sbn)
        synchronized(lock) {
            val a = app(c, sbn.packageName)
            bump(a, "wp")
            if (info?.level == Level.CRITICAL) bump(a, "c")
        }
        saveStats(c)
        if (info == null || !AutoPrefs.tidyOn(c)) return
        if (bundleOn(c) && (info.level == Level.LOW || info.level == Level.NORMAL) && !info.person && info.kind == Kind.OTHER) {
            runCatching { maybeBundle(service, info) }
        }
        if (clearOn(c) && !overflowQueued) {
            val count = runCatching { service.activeNotifications.orEmpty().count { it.packageName != c.packageName && it.isClearable } }.getOrDefault(0)
            if (count > maxTotal(c)) {
                overflowQueued = true
                scope.launch {
                    delay(8_000)
                    overflowQueued = false
                    runCatching { sweep(service, ageRules = false) }
                }
            }
        }
    }

    fun onRemoved(c: Context, sbn: StatusBarNotification, reason: Int) {
        if (sbn.packageName == c.packageName) {
            if (sbn.tag == BUNDLE_TAG) sbn.notification.extras.getString("bundlePkg")?.let { synchronized(bundles) { bundles.remove(it) } }
            return
        }
        val opened = reason == NotificationListenerService.REASON_CLICK
        val swiped = reason == NotificationListenerService.REASON_CANCEL
        if (!opened && !swiped) return
        val title = sbn.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        synchronized(lock) {
            val a = app(c, sbn.packageName)
            if (opened) { bump(a, "o"); bump(a, "wo") } else bump(a, "d")
            if (a.optInt("o") + a.optInt("d") > 200) { a.put("o", a.optInt("o") / 2); a.put("d", a.optInt("d") / 2) }   // recent habits matter most
            if (opened && title.isNotBlank()) {
                val messaging = sbn.notification.category == Notification.CATEGORY_MESSAGE || MSG_PKGS.containsMatchIn(sbn.packageName) ||
                    sbn.notification.actions.orEmpty().any { it.remoteInputs?.isNotEmpty() == true }
                if (messaging) {
                    val key = senderKey(sbn.packageName, title)
                    val who = stats(c).getJSONObject("who")
                    val s = senderScore(c, key)
                    who.put(key, JSONObject().put("s", s + 1.0).put("t", System.currentTimeMillis()).put("n", title.take(60)))
                    if (who.length() > 400) {
                        val weakest = who.keys().asSequence().minByOrNull { senderScore(c, it) }
                        weakest?.let { who.remove(it) }
                    }
                }
            }
        }
        saveStats(c)
    }

    /** Started when Android connects the listener: a sweep every 15 minutes while connected. */
    fun start(service: NotificationListenerService) {
        loop?.cancel()
        loop = scope.launch {
            delay(60_000)
            while (isActive) {
                runCatching { sweep(service, ageRules = true) }
                runCatching { advise(service.applicationContext) }
                delay(15 * 60_000L)
            }
        }
    }

    fun stop(c: Context) { loop?.cancel(); loop = null; saveStats(c, force = true) }

    // ------------------------------------------------------------------ clearing

    private fun inUse(c: Context): Boolean {
        val screenOn = c.getSystemService(PowerManager::class.java)?.isInteractive == true
        val locked = c.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        return screenOn && !locked
    }

    /**
     * One pass over the shade. [ageRules] clears by age (skipped while the user is actively on the phone, so nothing
     * vanishes while they read); the count limits always apply but never touch anything newer than two minutes.
     * [everythingUnimportant] (the "clear the rest" command) clears every Low and Normal one regardless of age.
     * Returns what was cleared.
     */
    fun sweep(l: NotificationListenerService, ageRules: Boolean, everythingUnimportant: Boolean = false): List<Info> {
        val c = l.applicationContext
        if (!everythingUnimportant && (!AutoPrefs.tidyOn(c) || !clearOn(c))) return emptyList()
        val now = System.currentTimeMillis()
        val infos = l.activeNotifications.orEmpty()
            .filter { it.packageName != c.packageName && (it.notification.flags and Notification.FLAG_GROUP_SUMMARY) == 0 }
            .mapNotNull { runCatching { rank(c, it) }.getOrNull() }
        val clear = LinkedHashMap<String, Pair<Info, String>>()
        val useAge = everythingUnimportant || (ageRules && !inUse(c))
        val hour = 3_600_000L
        for (i in infos) {
            val age = now - i.time
            when {
                i.level == Level.CRITICAL -> Unit
                everythingUnimportant && (i.level == Level.LOW || i.level == Level.NORMAL) -> clear[i.key] = i to "you asked to clear the rest"
                i.kind == Kind.CODE && age > 15 * 60_000L -> clear[i.key] = i to "one-time code older than 15 minutes"
                i.kind == Kind.EXPIRED && age > 30 * 60_000L -> clear[i.key] = i to "already done"
                !useAge -> Unit
                i.level == Level.LOW && age > lowHours(c) * hour -> clear[i.key] = i to "low priority, over ${lowHours(c)} h old"
                i.level == Level.NORMAL && age > normalHours(c) * hour -> clear[i.key] = i to "over ${normalHours(c)} h old"
                i.level == Level.HIGH && peopleHours(c) > 0 && age > peopleHours(c) * hour -> clear[i.key] = i to "unopened for ${peopleHours(c)} h — kept in the digest"
            }
        }
        // too many from one app: its oldest unimportant ones go
        infos.filter { it.key !in clear }.groupBy { it.pkg }.forEach { (_, list) ->
            val excess = list.size - maxPerApp(c)
            if (excess > 0) list.filter { (it.level == Level.LOW || it.level == Level.NORMAL) && now - it.time > FRESH_MS }
                .sortedBy { it.time }.take(excess).forEach { clear[it.key] = it to "more than ${maxPerApp(c)} from ${it.app}" }
        }
        // too many in total: Low first, then Normal, oldest first; stop once under the limit. High and Critical stay.
        var total = infos.count { it.key !in clear }
        for (lv in listOf(Level.LOW, Level.NORMAL)) {
            if (total <= maxTotal(c)) break
            infos.filter { it.key !in clear && it.level == lv && now - it.time > FRESH_MS }.sortedBy { it.time }.forEach {
                if (total > maxTotal(c)) { clear[it.key] = it to "over ${maxTotal(c)} notifications"; total-- }
            }
        }
        val done = clear.values.mapNotNull { (i, why) ->
            if (runCatching { l.cancelNotification(i.key) }.isFailure) return@mapNotNull null
            NotificationTidy.record(c, i.app, i.title, i.text, i.time, "cleared · ${i.level.label} · $why")
            i
        }
        if (done.isNotEmpty()) {
            log(c, done.size)
            runCatching { dropEmptySummaries(l, done.map { it.pkg }.toSet()) }
        }
        return done
    }

    /** An app's group header left with nothing under it (after clearing) is removed too. */
    private fun dropEmptySummaries(l: NotificationListenerService, pkgs: Set<String>) {
        val active = l.activeNotifications.orEmpty().filter { it.packageName in pkgs }
        val (summaries, children) = active.partition { (it.notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0 }
        summaries.filter { s -> s.isClearable && !s.isOngoing && s.notification.group != null && children.none { it.packageName == s.packageName && it.notification.group == s.notification.group } }
            .forEach { runCatching { l.cancelNotification(it.key) } }
    }

    private fun log(c: Context, n: Int) {
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val pr = p(c)
        val today = if (pr.getString("day", "") == day) pr.getInt("dayCount", 0) else 0
        pr.edit().putString("day", day).putInt("dayCount", today + n).putLong("lastClear", System.currentTimeMillis())
            .putInt("total", pr.getInt("total", 0) + n).apply()
        repeat(n) { runCatching { NotificationTidy.countOne(c) } }
    }

    // ------------------------------------------------------------------ bundling

    private val bundles = HashMap<String, MutableList<String>>()

    private fun maybeBundle(l: NotificationListenerService, info: Info) {
        val c = l.applicationContext
        if (ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        if (MSG_PKGS.containsMatchIn(info.pkg) || EmailWatch.isEmailApp(info.pkg) || info.pkg in AutoPrefs.muted(c)) return   // chats and email keep their own reply buttons
        val mine = l.activeNotifications.orEmpty().filter {
            it.packageName == info.pkg && (it.notification.flags and Notification.FLAG_GROUP_SUMMARY) == 0
        }.mapNotNull { runCatching { rank(c, it) }.getOrNull() }
            .filter { (it.level == Level.LOW || it.level == Level.NORMAL) && !it.person && it.kind == Kind.OTHER }
        val already = synchronized(bundles) { bundles.containsKey(info.pkg) }
        if (!already && mine.size < 4) return
        val lines = synchronized(bundles) {
            val list = bundles.getOrPut(info.pkg) { mutableListOf() }
            mine.sortedBy { it.time }.forEach { i -> list += listOf(i.title, i.text).filter { it.isNotBlank() }.joinToString(": ").take(120) }
            while (list.size > 60) list.removeAt(0)
            list.toList()
        }
        mine.forEach { i ->
            if (runCatching { l.cancelNotification(i.key) }.isSuccess) NotificationTidy.record(c, i.app, i.title, i.text, i.time, "bundled")
        }
        if (mine.isNotEmpty()) runCatching { dropEmptySummaries(l, setOf(info.pkg)) }
        post(c, info.pkg, info.app, lines)
    }

    private fun post(c: Context, pkg: String, app: String, lines: List<String>) {
        val nm = c.getSystemService(NotificationManager::class.java)
        val ch = "spartan_bundles"
        if (nm.getNotificationChannel(ch) == null) {
            nm.createNotificationChannel(NotificationChannel(ch, "Bundled notifications", NotificationManager.IMPORTANCE_LOW).apply {
                setSound(null, null); enableVibration(false); setShowBadge(false)
            })
        }
        val open = c.packageManager.getLaunchIntentForPackage(pkg)?.let {
            PendingIntent.getActivity(c, pkg.hashCode(), it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val style = NotificationCompat.InboxStyle()
        lines.takeLast(6).reversed().forEach { style.addLine(it) }
        if (lines.size > 6) style.setSummaryText("+${lines.size - 6} more · all in your digest")
        val b = NotificationCompat.Builder(c, ch)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("$app · ${lines.size} notifications")
            .setContentText(lines.lastOrNull().orEmpty())
            .setStyle(style)
            .setOnlyAlertOnce(true).setSilent(true).setAutoCancel(true)
            .setTimeoutAfter(normalHours(c) * 3_600_000L)
            .addExtras(android.os.Bundle().apply { putString("bundlePkg", pkg) })
        open?.let { b.setContentIntent(it) }
        runCatching { nm.notify(BUNDLE_TAG, pkg.hashCode(), b.build()) }
    }

    // ------------------------------------------------------------------ fixing noise at the source

    /** Apps that sent a lot this week and were never opened (and never sent anything important). */
    fun noisy(c: Context): List<Triple<String, String, Int>> = synchronized(lock) {
        val apps = stats(c).getJSONObject("apps")
        apps.keys().asSequence().mapNotNull { pkg ->
            val a = apps.getJSONObject(pkg)
            val sent = a.optInt("wp")
            val system = pkg == "android" || pkg.startsWith("com.android.") || pkg.startsWith("com.oplus.") || pkg.startsWith("com.coloros.") || pkg == c.packageName
            if (!system && sent >= 30 && a.optInt("wo") == 0 && a.optInt("c") == 0 && pkg !in keepApps(c)) Triple(pkg, labelOf(c, pkg), sent) else null
        }.sortedByDescending { it.third }.toList()
    }

    private fun advise(c: Context) {
        val s = stats(c)
        val started = synchronized(lock) { s.optLong("week") }
        val now = System.currentTimeMillis()
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        if (adviseOn(c) && now - started > 3 * 86_400_000L && p(c).getString("adviseDay", "") != day) {
            val advised = p(c).getStringSet("advised", emptySet())!!
            val pick = noisy(c).firstOrNull { it.first !in advised && it.first !in AutoPrefs.muted(c) }
            if (pick != null) {
                p(c).edit().putString("adviseDay", day).putStringSet("advised", advised + pick.first).apply()
                suggestOff(c, pick.first, pick.second, pick.third, (now - started) / 86_400_000L)
            }
        }
        if (now - started > 7 * 86_400_000L) synchronized(lock) {   // a new week: start the counts again
            val apps = s.getJSONObject("apps")
            apps.keys().forEach { k -> apps.getJSONObject(k).apply { put("wp", 0); put("wo", 0); put("c", 0) } }
            s.put("week", now)
            saveStats(c, force = true)
        }
    }

    private fun suggestOff(c: Context, pkg: String, label: String, sent: Int, days: Long) {
        if (ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = c.getSystemService(NotificationManager::class.java)
        val ch = com.masterchief.v2.sound.Tones.channel(c, "spartan_noise", "Noisy app suggestions", NotificationManager.IMPORTANCE_LOW, com.masterchief.v2.sound.Sfx.NUDGE)
        val id = 7700 + (pkg.hashCode() and 0xff)
        val settings = PendingIntent.getActivity(
            c, id,
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        fun act(choice: String, rc: Int) = PendingIntent.getBroadcast(
            c, rc,
            Intent(c, AutoReceiver::class.java).setAction(AutoReceiver.ACTION_NOISY).putExtra("pkg", pkg).putExtra("choice", choice).putExtra("notif", id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        nm.notify(
            id,
            NotificationCompat.Builder(c, ch)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle("$label is just noise")
                .setStyle(NotificationCompat.BigTextStyle().bigText("$label sent $sent notifications in $days days and you opened none. Turn its notifications off, or let Spartan quietly collect them into your digest?"))
                .setContentText("$sent notifications, none opened")
                .addAction(0, "Turn off", settings)
                .addAction(0, "Quiet it", act("quiet", id + 1))
                .addAction(0, "Keep", act("keep", id + 2))
                .setAutoCancel(true).build()
        )
        runCatching {
            com.masterchief.v2.SpartanApp.instance.conversation.note(
                com.masterchief.v2.conversation.Persona.CORTANA,
                "🔕 $label sent $sent notifications in $days days and you opened none. Want me to quiet it, or turn its notifications off?"
            )
        }
    }

    fun noisyChoice(c: Context, pkg: String, choice: String) {
        when (choice) {
            "quiet" -> { AutoPrefs.setMuted(c, AutoPrefs.muted(c) + pkg); if (!AutoPrefs.tidyOn(c)) AutoPrefs.setTidyOn(c, true) }
            "keep" -> setKeepApps(c, keepApps(c) + pkg)
        }
    }

    // ------------------------------------------------------------------ for Cortana and the panel

    fun clearedToday(c: Context): Int {
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        return if (p(c).getString("day", "") == day) p(c).getInt("dayCount", 0) else 0
    }
    fun clearedTotal(c: Context) = p(c).getInt("total", 0)

    /** The shade right now, sorted most important first. */
    fun snapshot(l: NotificationListenerService): List<Info> {
        val c = l.applicationContext
        return l.activeNotifications.orEmpty()
            .filter { it.packageName != c.packageName && (it.notification.flags and Notification.FLAG_GROUP_SUMMARY) == 0 }
            .mapNotNull { runCatching { rank(c, it) }.getOrNull() }
            .sortedWith(compareBy<Info> { it.level.ordinal }.thenByDescending { it.time })
    }

    /** Add, remove, block or list VIPs. [who] is a person's name or an app. */
    fun vip(c: Context, action: String, who: String?, isApp: Boolean = false): String {
        val name = who?.let { norm(it) }.orEmpty()
        val pkg = if (isApp && name.length >= 2) com.masterchief.v2.phone.Apps.find(c, who!!) else null
        if (isApp && name.isNotBlank() && pkg == null) return "No installed app called \"$who\"."
        return when (action.lowercase()) {
            "add" -> {
                if (name.isBlank()) return "Say who to add."
                val entry = pkg?.pkg ?: name
                putSet(c, "vip", vips(c) + entry)
                putSet(c, "notVip", notVips(c) - name)
                putSet(c, "blocked", blocked(c) - name)
                if (pkg != null) AutoPrefs.setMuted(c, AutoPrefs.muted(c) - pkg.pkg)
                "${pkg?.label ?: who} is now a VIP — always let through, never held or cleared."
            }
            "remove" -> {
                if (name.isBlank()) return "Say who to remove."
                putSet(c, "vip", vips(c) - name - (pkg?.pkg ?: ""))
                putSet(c, "notVip", notVips(c) + name)
                "${pkg?.label ?: who} is no longer a VIP (and won't be re-learned)."
            }
            "never", "block" -> {
                if (name.isBlank()) return "Say who."
                putSet(c, "vip", vips(c) - name - (pkg?.pkg ?: ""))
                if (pkg != null) NotificationTidy.mute(c, pkg.label, true)
                else { putSet(c, "blocked", blocked(c) + name); "Notifications from $who will always count as low priority and be cleared early." }
            }
            else -> {
                val manual = vips(c).map { v -> if (v.contains('.')) labelOf(c, v) else v.replaceFirstChar { ch -> ch.titlecase() } }
                val learned = learnedVips(c).filter { (n, _) -> manual.none { norm(it) == norm(n) } }
                val blockedL = blocked(c)
                buildString {
                    append("VIPs you added: ").append(manual.ifEmpty { listOf("none") }.joinToString(", ")).append('\n')
                    append("VIPs Spartan learned: ").append(learned.ifEmpty { listOf("none yet" to "") }.joinToString(", ") { (n, a) -> if (a.isBlank()) n else "$n ($a)" }).append('\n')
                    if (blockedL.isNotEmpty()) append("Always low priority: ").append(blockedL.joinToString(", ")).append('\n')
                    val keep = keepApps(c).map { labelOf(c, it) }
                    if (keep.isNotEmpty()) append("Never cleared: ").append(keep.joinToString(", "))
                }.trim()
            }
        }
    }

    /** A short report for "how are my notifications?" */
    fun report(c: Context): String {
        val l = NotificationTidy.listener
        val now = l?.let { snapshot(it) }.orEmpty()
        val byLevel = Level.entries.joinToString(", ") { lv -> "${now.count { it.level == lv }} ${lv.label.lowercase()}" }
        val noisy = noisy(c).take(5)
        return buildString {
            append(if (l == null) "Notification access is not connected.\n" else "Showing now: ${now.size} ($byLevel).\n")
            append("Cleared today: ${clearedToday(c)}; all time: ${clearedTotal(c)}.\n")
            append("Limits: ${maxTotal(c)} total, ${maxPerApp(c)} per app; low priority cleared after ${lowHours(c)} h, normal after ${normalHours(c)} h, ")
            append(if (peopleHours(c) == 0) "messages from people never.\n" else "unopened messages from people moved to the digest after ${peopleHours(c)} h.\n")
            if (now.isNotEmpty()) append("Most important now: ").append(now.take(6).joinToString("; ") { "${it.app}: ${it.title.take(40)} [${it.level.label}]" }).append('\n')
            if (noisy.isNotEmpty()) append("Never-opened noisy apps this week: ").append(noisy.joinToString(", ") { "${it.second} (${it.third})" })
        }.trim()
    }

    /** Explains how one app's notifications are treated. */
    fun explain(c: Context, app: String): String {
        val a = com.masterchief.v2.phone.Apps.find(c, app) ?: return "No installed app called \"$app\"."
        val (o, d) = habit(c, a.pkg)
        val l = NotificationTidy.listener
        val showing = l?.let { snapshot(it) }.orEmpty().filter { it.pkg == a.pkg }
        return buildString {
            append("${a.label}: you opened $o and swiped away $d of its notifications recently.")
            when {
                a.pkg in keepApps(c) -> append(" It's on the never-clear list.")
                a.pkg in AutoPrefs.muted(c) -> append(" It's muted into the digest.")
            }
            showing.take(5).forEach { append("\n· ${it.title.take(50)} — ${it.level.label} (${it.why})") }
        }
    }

    // ------------------------------------------------------------------ panel helpers

    fun keepApp(c: Context, app: String, on: Boolean): String {
        val a = com.masterchief.v2.phone.Apps.find(c, app) ?: return "No installed app called \"$app\"."
        setKeepApps(c, if (on) keepApps(c) + a.pkg else keepApps(c) - a.pkg)
        return if (on) "${a.label} will never be cleared or bundled." else "${a.label} is managed normally again."
    }

    fun removeVipEntry(c: Context, entry: String) {
        putSet(c, "vip", vips(c) - entry)
    }

    fun forgetLearned(c: Context, name: String) = putSet(c, "notVip", notVips(c) + norm(name))
    fun unblock(c: Context, name: String) = putSet(c, "blocked", blocked(c) - name)

    fun manualLabels(c: Context): List<Pair<String, String>> =
        vips(c).map { v -> v to (if (v.contains('.')) labelOf(c, v) else v.replaceFirstChar { ch -> ch.titlecase() }) }.sortedBy { it.second }

    fun appLabel(c: Context, pkg: String) = labelOf(c, pkg)
}
