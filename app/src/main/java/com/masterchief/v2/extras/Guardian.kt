package com.masterchief.v2.extras

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.provider.Telephony
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import androidx.core.content.ContextCompat
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.conversation.Persona
import com.masterchief.v2.phone.NotificationItem
import com.masterchief.v2.sound.Sfx
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.security.MessageDigest
import java.util.function.Consumer
import kotlin.coroutines.resume

/** Says who's calling, out loud, when the phone rings (only when the ringer is on). */
object CallAnnouncer {
    private const val PREFS = "guardian"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    @Volatile private var lastKey = ""

    fun mode(c: Context) = c.getSharedPreferences(PREFS, 0).getString("announce", "always") ?: "always"
    fun setMode(c: Context, m: String) = c.getSharedPreferences(PREFS, 0).edit().putString("announce", m).apply()

    private val rings = com.masterchief.v2.voice.Discreet.Rings()
    /** Some phones put the name in the title, others below it. */
    private fun caller(title: String, text: String) = person(title).ifBlank { person(text) }
    private fun person(t: String) = t.replace(Regex("(?i)incoming (voice |video )?call|ongoing call|missed call|(?:voice |video )?call from"), "").trim(' ', ':', '-', '·').lowercase()
    fun ended(title: String, text: String) = rings.over(caller(title, text), System.currentTimeMillis())

    fun onNotification(c: Context, item: NotificationItem, category: String?) {
        if (category != Notification.CATEGORY_CALL) return
        val name = caller(item.title, item.text)
        val ringing = c.getSystemService(AudioManager::class.java).mode == AudioManager.MODE_RINGTONE || Regex("incoming|ringing|call from", RegexOption.IGNORE_CASE).containsMatchIn(item.title + " " + item.text)
        if (!ringing) rings.answered(name) else if (rings.ring(name, System.currentTimeMillis())) com.masterchief.v2.auto.Pocket.rangTwice(c)
        val m = mode(c)
        if (m == "off" || (m == "driving" && !com.masterchief.v2.auto.AutoPrefs.driving(c))) return
        if (!Regex("incoming|calling|ringing|call from|voice call|video call", RegexOption.IGNORE_CASE).containsMatchIn(item.text + " " + item.title + " " + item.app) &&
            !item.pkg.contains("dialer") && !item.pkg.contains("telecom") && !item.pkg.contains("incall")) return
        val am = c.getSystemService(AudioManager::class.java)
        if (am.ringerMode != AudioManager.RINGER_MODE_NORMAL) return
        val key = item.title + (item.time / 30_000)
        if (key == lastKey) return
        lastKey = key
        val who = item.title.replace(Regex("(?i)incoming (voice |video )?call|ongoing call"), "").trim().ifBlank { "unknown number" }
        val video = item.text.contains("video", true)
        scope.launch {
            delay(1800)
            // the phone is ringing already: in a pocket the name stays private
            if (!com.masterchief.v2.auto.Pocket.maySpeak(SpartanApp.instance, quiet = true)) return@launch
            runCatching { SpartanApp.instance.voice.speak(Persona.CORTANA, "${if (video) "Video call" else "Call"} from $who.", SpartanApp.instance.settings.current().voice) }
        }
    }
}

/**
 * Lost-phone mode. From any phone, text this phone "SPARTAN <code> RING" or "SPARTAN <code> LOCATE":
 * it rings at full volume even on silent, or replies with its location and battery. Also alerts a trusted
 * number if the SIM card is changed.
 */
object LostPhone {
    private const val PREFS = "guardian"

    fun enabled(c: Context) = c.getSharedPreferences(PREFS, 0).getString("code_hash", null) != null
    fun trusted(c: Context) = c.getSharedPreferences(PREFS, 0).getString("trusted", "").orEmpty()

    private fun hash(s: String) = MessageDigest.getInstance("SHA-256").digest(("spartan|" + s.trim().lowercase()).toByteArray()).joinToString("") { "%02x".format(it) }

    fun setup(c: Context, code: String, trustedNumber: String?): String {
        if (code.isBlank()) {
            c.getSharedPreferences(PREFS, 0).edit().remove("code_hash").apply()
            return "Lost-phone mode is off."
        }
        if (code.trim().length < 4 || code.contains(' ')) return "Use a secret word of at least 4 characters, no spaces."
        c.getSharedPreferences(PREFS, 0).edit().putString("code_hash", hash(code)).putString("trusted", trustedNumber?.trim().orEmpty()).apply()
        rememberSim(c)
        return "Lost-phone mode is on. From any phone, text this phone “SPARTAN ${code.trim()} RING” to make it ring loudly, " +
            "or “SPARTAN ${code.trim()} LOCATE” to get its location by text." +
            (if (!trustedNumber.isNullOrBlank()) " If the SIM card is changed, I'll text ${trustedNumber.trim()}." else "")
    }

    fun permissionsOk(c: Context) = listOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS, Manifest.permission.ACCESS_FINE_LOCATION)
        .all { ContextCompat.checkSelfPermission(c, it) == PackageManager.PERMISSION_GRANTED }

    fun onSms(c: Context, from: String, body: String) {
        val m = Regex("^\\s*spartan\\s+(\\S+)\\s+(ring|locate|find|where)\\b", RegexOption.IGNORE_CASE).find(body) ?: return
        val stored = c.getSharedPreferences(PREFS, 0).getString("code_hash", null) ?: return
        if (hash(m.groupValues[1]) != stored) return
        when (m.groupValues[2].lowercase()) {
            "ring" -> { ring(c); reply(c, from, "Spartan OS: ringing at full volume for 60 seconds.") }
            else -> CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { reply(c, from, whereAmI(c)) }
        }
    }

    private var player: MediaPlayer? = null

    fun ring(c: Context, seconds: Int = 60) {
        val am = c.getSystemService(AudioManager::class.java)
        runCatching { am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0) }
        player?.release()
        player = runCatching {
            MediaPlayer().apply {
                setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                setDataSource(c, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE))
                isLooping = true; prepare(); start()
            }
        }.getOrNull()
        Handler(Looper.getMainLooper()).postDelayed({ player?.let { runCatching { it.stop() }; it.release() }; player = null }, seconds * 1000L)
    }

    @SuppressLint("MissingPermission")
    private suspend fun location(c: Context): Location? {
        if (ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return null
        val lm = c.getSystemService(LocationManager::class.java)
        for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            if (!runCatching { lm.isProviderEnabled(provider) }.getOrDefault(false)) continue
            val l = withTimeoutOrNull(25_000) {
                suspendCancellableCoroutine<Location?> { cont ->
                    lm.getCurrentLocation(provider, null, ContextCompat.getMainExecutor(c), Consumer { if (cont.isActive) cont.resume(it) })
                }
            }
            if (l != null) return l
        }
        return listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
    }

    private suspend fun whereAmI(c: Context): String {
        val l = location(c)
        val battery = c.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return if (l == null) "Spartan OS: location unavailable (location is off). Battery $battery%."
        else "Spartan OS: phone is here https://maps.google.com/?q=${"%.6f".format(l.latitude)},${"%.6f".format(l.longitude)} " +
            "(±${l.accuracy.toInt()} m, ${((System.currentTimeMillis() - l.time) / 60_000)} min ago). Battery $battery%."
    }

    @SuppressLint("MissingPermission")
    private fun reply(c: Context, to: String, text: String) {
        if (ContextCompat.checkSelfPermission(c, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) return
        runCatching { c.getSystemService(SmsManager::class.java).sendMultipartTextMessage(to, null, ArrayList(listOf(text)), null, null) }
    }

    @SuppressLint("MissingPermission")
    private fun simSignature(c: Context): String? {
        if (ContextCompat.checkSelfPermission(c, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return null
        return runCatching {
            c.getSystemService(SubscriptionManager::class.java).activeSubscriptionInfoList.orEmpty()
                .joinToString("|") { "${it.carrierName}:${it.mccString}${it.mncString}:${it.cardId}" }
        }.getOrNull()
    }

    fun rememberSim(c: Context) { simSignature(c)?.let { c.getSharedPreferences(PREFS, 0).edit().putString("sim", it).apply() } }

    /** On boot: has the SIM changed? Tell the trusted number, with the location. */
    fun checkSim(c: Context) {
        if (!enabled(c)) return
        val now = simSignature(c) ?: return
        val before = c.getSharedPreferences(PREFS, 0).getString("sim", null)
        if (before == null) { rememberSim(c); return }
        if (now == before) return
        rememberSim(c)
        val trusted = trusted(c).takeIf { it.isNotBlank() } ?: return
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { reply(c, trusted, "Spartan OS alert: the SIM card in this phone was changed. " + whereAmI(c)) }
    }
}

class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val msgs = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        val from = msgs.firstOrNull()?.originatingAddress ?: return
        val body = msgs.joinToString("") { it.messageBody.orEmpty() }
        if (body.trimStart().startsWith("spartan", true)) LostPhone.onSms(c.applicationContext, from, body)
    }
}

/** Steps, screen time, phone health and the weekly debrief. */
object Wellbeing {
    private const val PREFS = "wellbeing"

    /** Reads the step counter (cumulative since boot) and keeps a per-day total. */
    suspend fun sampleSteps(c: Context) {
        if (ContextCompat.checkSelfPermission(c, Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED) return
        val sm = c.getSystemService(android.hardware.SensorManager::class.java)
        val sensor = sm.getDefaultSensor(android.hardware.Sensor.TYPE_STEP_COUNTER) ?: return
        val value = withTimeoutOrNull(5000) {
            suspendCancellableCoroutine<Float> { cont ->
                val l = object : android.hardware.SensorEventListener {
                    override fun onSensorChanged(e: android.hardware.SensorEvent) { sm.unregisterListener(this); if (cont.isActive) cont.resume(e.values[0]) }
                    override fun onAccuracyChanged(s: android.hardware.Sensor?, a: Int) {}
                }
                sm.registerListener(l, sensor, android.hardware.SensorManager.SENSOR_DELAY_NORMAL)
                cont.invokeOnCancellation { sm.unregisterListener(l) }
            }
        } ?: return
        val p = c.getSharedPreferences(PREFS, 0)
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        val last = p.getFloat("last", -1f)
        val add = if (last < 0 || value < last) 0f else value - last   // counter resets on reboot
        val total = (if (p.getString("day", "") == today) p.getInt("steps_$today", 0) else 0) + add.toInt()
        p.edit().putFloat("last", value).putString("day", today).putInt("steps_$today", total).apply()
        if (total >= 10_000) Medals.award(c, "iron_will")
    }

    fun steps(c: Context, days: Int): String {
        val p = c.getSharedPreferences(PREFS, 0)
        if (ContextCompat.checkSelfPermission(c, Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED)
            return "NO ACCESS: step counting needs the Physical activity permission (Systems → Extras → Wellbeing)."
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
        val list = (0 until days.coerceIn(1, 30)).map { i ->
            val d = fmt.format(java.util.Date(System.currentTimeMillis() - i * 86_400_000L)); d to p.getInt("steps_$d", 0)
        }
        return "STEPS (counted while Spartan OS runs in the background):\n" + list.joinToString("\n") { "${it.first}: ${"%,d".format(it.second)}" } +
            "\nAverage: ${"%,d".format(list.map { it.second }.average().toInt())}"
    }

    fun screenTime(c: Context, days: Int): String {
        if (!com.masterchief.v2.memory.Habits.usageGranted(c)) return "NO ACCESS: screen time needs App usage access (Systems → Permissions & startup → Phone Access)."
        val usm = c.getSystemService(android.app.usage.UsageStatsManager::class.java)
        val end = System.currentTimeMillis()
        val cal = java.util.Calendar.getInstance().apply { set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); add(java.util.Calendar.DAY_OF_YEAR, -(days.coerceIn(1, 14) - 1)) }
        val start = cal.timeInMillis
        val stats = usm.queryAndAggregateUsageStats(start, end).values.filter { it.totalTimeInForeground > 60_000 && it.packageName != c.packageName }
        val total = stats.sumOf { it.totalTimeInForeground }
        var unlocks = 0
        var lateMin = 0L
        val ev = usm.queryEvents(start, end)
        val e = android.app.usage.UsageEvents.Event()
        var lastResume = 0L
        while (ev.hasNextEvent()) {
            ev.getNextEvent(e)
            if (e.eventType == android.app.usage.UsageEvents.Event.KEYGUARD_HIDDEN) unlocks++
            if (e.eventType == android.app.usage.UsageEvents.Event.ACTIVITY_RESUMED) lastResume = e.timeStamp
            if (e.eventType == android.app.usage.UsageEvents.Event.ACTIVITY_PAUSED && lastResume > 0) {
                val h = java.util.Calendar.getInstance().apply { timeInMillis = lastResume }.get(java.util.Calendar.HOUR_OF_DAY)
                if (h >= 23 || h < 5) lateMin += (e.timeStamp - lastResume) / 60_000
                lastResume = 0
            }
        }
        val pm = c.packageManager
        fun label(p: String) = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(p, 0)).toString() }.getOrDefault(p)
        fun hm(ms: Long) = "${ms / 3_600_000}h ${(ms / 60_000) % 60}m"
        return "SCREEN TIME — ${if (days <= 1) "today" else "last $days days"}: ${hm(total)} (avg ${hm(total / days.coerceAtLeast(1))}/day) · unlocks: $unlocks" +
            " · after 11pm: ${lateMin} min\nTop apps:\n" +
            stats.sortedByDescending { it.totalTimeInForeground }.take(8).joinToString("\n") { "  ${label(it.packageName)}: ${hm(it.totalTimeInForeground)}" }
    }

    fun phoneHealth(c: Context): String {
        val sb = StringBuilder("PHONE HEALTH\n")
        val bi = c.registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (bi != null) {
            val level = bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / bi.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            val temp = bi.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0
            val health = when (bi.getIntExtra(BatteryManager.EXTRA_HEALTH, 0)) {
                BatteryManager.BATTERY_HEALTH_GOOD -> "good"; BatteryManager.BATTERY_HEALTH_OVERHEAT -> "OVERHEATING"
                BatteryManager.BATTERY_HEALTH_DEAD -> "worn out"; BatteryManager.BATTERY_HEALTH_COLD -> "too cold"; else -> "unknown"
            }
            sb.append("Battery: $level% · ${"%.1f".format(temp)}°C${if (temp >= 42) " (HOT)" else ""} · health $health\n")
        }
        runCatching { sb.append("Storage: ").append(com.masterchief.v2.auto.StorageAdvisor.summaryLine()).append('\n') }
        if (com.masterchief.v2.memory.Habits.usageGranted(c)) runCatching {
            val nsm = c.getSystemService(android.app.usage.NetworkStatsManager::class.java)
            val start = java.util.Calendar.getInstance().apply { set(java.util.Calendar.DAY_OF_MONTH, 1); set(java.util.Calendar.HOUR_OF_DAY, 0) }.timeInMillis
            fun total(type: Int) = nsm.querySummaryForDevice(type, null, start, System.currentTimeMillis()).let { it.rxBytes + it.txBytes }
            val mobile = total(android.net.ConnectivityManager.TYPE_MOBILE)
            val wifi = total(android.net.ConnectivityManager.TYPE_WIFI)
            sb.append("Data this month: mobile ${mobile / 1_048_576} MB · Wi-Fi ${wifi / 1_048_576} MB\n")
            val byUid = mutableMapOf<Int, Long>()
            val s = nsm.querySummary(android.net.ConnectivityManager.TYPE_MOBILE, null, start, System.currentTimeMillis())
            val b = android.app.usage.NetworkStats.Bucket()
            while (s.hasNextBucket()) { s.getNextBucket(b); byUid[b.uid] = (byUid[b.uid] ?: 0) + b.rxBytes + b.txBytes }
            s.close()
            val pm = c.packageManager
            sb.append("Mobile data by app: " + byUid.entries.sortedByDescending { it.value }.take(5).joinToString { (uid, bytes) ->
                "${pm.getPackagesForUid(uid)?.firstOrNull()?.let { p -> runCatching { pm.getApplicationLabel(pm.getApplicationInfo(p, 0)).toString() }.getOrDefault(p) } ?: "system"} ${bytes / 1_048_576} MB"
            } + "\n")
        }
        sb.append('\n').append(Rampancy.report(c, 7))
        return sb.toString().trim()
    }

    /** Sunday evening: the weekly debrief — screen time, steps, money, clean-up, medals, AI health. */
    suspend fun debrief(c: Context, deliver: Boolean): String {
        val facts = buildString {
            append(runCatching { screenTime(c, 7) }.getOrDefault("")).append("\n\n")
            append(runCatching { steps(c, 7) }.getOrDefault("")).append("\n\n")
            append(runCatching { com.masterchief.v2.finance.Ledger.summary(c, "last 7 days") }.getOrDefault("")).append("\n\n")
            append(Medals.text(c)).append("\n\n")
            append(Rampancy.report(c, 7))
        }
        val text = runCatching {
            SpartanApp.instance.router.chat(
                com.masterchief.v2.ai.Role.CORTANA,
                "You are Cortana giving the user their weekly debrief. From ONLY these facts write at most 130 words: screen time and late nights, " +
                    "steps, money in one line, medals earned, and one or two kind, specific suggestions for next week. Plain text, no markdown.",
                listOf(com.masterchief.v2.ai.ChatMessage(true, facts)),
            ).text.trim()
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: facts.take(1200)
        if (deliver) {
            com.masterchief.v2.finance.MoneyWatch.notify(c, "📋 Weekly debrief", text, 55000, Sfx.BRIEFING, channel = "debrief", channelName = "Weekly debrief")
            runCatching { SpartanApp.instance.conversation.note(Persona.CORTANA, "📋 WEEKLY DEBRIEF\n$text") }
            c.getSharedPreferences(PREFS, 0).edit().putLong("debrief", System.currentTimeMillis()).apply()
        }
        return text
    }

    fun debriefDue(c: Context): Boolean {
        val cal = java.util.Calendar.getInstance()
        return c.getSharedPreferences(PREFS, 0).getBoolean("debrief_on", true) &&
            cal.get(java.util.Calendar.DAY_OF_WEEK) == java.util.Calendar.SUNDAY && cal.get(java.util.Calendar.HOUR_OF_DAY) >= 19 &&
            System.currentTimeMillis() - c.getSharedPreferences(PREFS, 0).getLong("debrief", 0) > 5 * 86_400_000L
    }
}
