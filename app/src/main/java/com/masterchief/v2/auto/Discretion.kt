package com.masterchief.v2.auto

import android.Manifest
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.conversation.Persona
import com.masterchief.v2.sound.Sfx
import com.masterchief.v2.voice.WakeWord
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import kotlin.coroutines.resume

/**
 * Discretion: Spartan decides how to tell you something (silence, a vibration, a sound, or speaking) from how
 * important it is and where the phone is right now.
 *
 *  - In a pocket or bag: never speaks; vibrates in a rhythm that says how important it is.
 *  - Earbuds in: speaks Important and Urgent things quietly in your ear.
 *  - In your hand / on the desk: a sound, and Urgent things are spoken.
 *  - Face down, night hours, a meeting in the calendar, the phone's Do not disturb or "quiet mode": only Urgent.
 *  - Less important things wait, and are summed up when you next unlock the phone.
 *
 * It learns: sources you keep ignoring move down a level, sources you act on quickly move up (never above
 * Important unless they started as Urgent). Cortana's vibrations are light and quick, Chief's heavier and longer.
 */
object Discretion {

    enum class Level(val label: String) { LOW("Low"), NORMAL("Normal"), IMPORTANT("Important"), URGENT("Urgent") }

    enum class Place(val label: String) {
        POCKET("In a pocket or bag"), FACE_DOWN("Face down"), HAND("In your hand"), DESK("On a surface, screen off")
    }

    data class Situation(
        val place: Place, val earbuds: Boolean, val meeting: Boolean, val night: Boolean,
        val dnd: Boolean, val ringer: Int, val driving: Boolean, val quietUntil: Long,
    ) {
        fun describe(): String = buildList {
            add(place.label)
            if (earbuds) add("earbuds in")
            if (meeting) add("in a meeting")
            if (night) add("night hours")
            if (dnd) add("Do not disturb")
            if (ringer == AudioManager.RINGER_MODE_SILENT) add("phone on silent")
            if (ringer == AudioManager.RINGER_MODE_VIBRATE) add("phone on vibrate")
            if (driving) add("driving")
            if (quietUntil > System.currentTimeMillis()) add("quiet mode")
        }.joinToString(" · ")
    }

    /** What was decided for one alert (shown in Systems → Discretion). */
    data class Decision(val at: Long, val title: String, val level: Level, val situation: String, val action: String)

    private const val PREFS = "discretion"
    private fun p(c: Context) = c.applicationContext.getSharedPreferences(PREFS, 0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun on(c: Context) = p(c).getBoolean("on", true)
    fun setOn(c: Context, v: Boolean) = p(c).edit().putBoolean("on", v).apply()

    // ---------------------------------------------------------------- quiet mode ("only urgent for 2 hours")

    fun quietUntil(c: Context) = p(c).getLong("quiet_until", 0)
    fun quietAllows(c: Context): Level = runCatching { Level.valueOf(p(c).getString("quiet_allow", "URGENT")!!) }.getOrDefault(Level.URGENT)

    fun setQuiet(c: Context, hours: Double, allow: Level = Level.URGENT): String {
        if (hours <= 0) { p(c).edit().putLong("quiet_until", 0).apply(); return "Quiet mode off: back to normal." }
        val until = System.currentTimeMillis() + (hours * 3_600_000).toLong()
        p(c).edit().putLong("quiet_until", until).putString("quiet_allow", allow.name).apply()
        val t = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(until))
        return "Quiet until $t: only ${if (allow == Level.URGENT) "urgent" else "important and urgent"} things will reach you."
    }

    // ---------------------------------------------------------------- sensing

    /** Where the phone is and what's going on, read from the sensors in well under a second. */
    suspend fun sense(c: Context): Situation {
        val pm = c.getSystemService(PowerManager::class.java)
        val km = c.getSystemService(KeyguardManager::class.java)
        val am = c.getSystemService(AudioManager::class.java)
        val nm = c.getSystemService(NotificationManager::class.java)
        val inUse = pm.isInteractive && !km.isKeyguardLocked
        val r = readSensors(c)
        val place = when {
            inUse -> Place.HAND
            r.near == true && r.faceDown -> Place.FACE_DOWN
            r.near == true && (r.lux == null || r.lux < 15f) -> Place.POCKET
            r.near == null && (r.lux != null && r.lux < 3f) && !r.flat -> Place.POCKET
            else -> Place.DESK
        }
        val earbuds = runCatching {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
                it.type in setOf(
                    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADSET,
                    AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET,
                )
            }
        }.getOrDefault(false)
        return Situation(
            place = place, earbuds = earbuds, meeting = inMeeting(c), night = isNight(c),
            dnd = nm.currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL,
            ringer = am.ringerMode, driving = AutoPrefs.driving(c), quietUntil = quietUntil(c),
        )
    }

    private class Reading(val near: Boolean?, val lux: Float?, val faceDown: Boolean, val flat: Boolean)

    private suspend fun readSensors(c: Context): Reading {
        val sm = c.getSystemService(SensorManager::class.java) ?: return Reading(null, null, false, false)
        val prox = sm.getDefaultSensor(Sensor.TYPE_PROXIMITY)
        val light = sm.getDefaultSensor(Sensor.TYPE_LIGHT)
        val acc = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        var near: Boolean? = null
        var lux: Float? = null
        var z: Float? = null
        var tilt = 0f
        withTimeoutOrNull(700) {
            suspendCancellableCoroutine<Unit> { cont ->
                val l = object : SensorEventListener {
                    override fun onSensorChanged(e: SensorEvent) {
                        when (e.sensor.type) {
                            Sensor.TYPE_PROXIMITY -> near = e.values[0] < minOf(e.sensor.maximumRange, 3f)
                            Sensor.TYPE_LIGHT -> lux = e.values[0]
                            Sensor.TYPE_ACCELEROMETER -> { z = e.values[2]; tilt = kotlin.math.abs(e.values[0]) + kotlin.math.abs(e.values[1]) }
                        }
                        val have = (prox == null || near != null) && (light == null || lux != null) && (acc == null || z != null)
                        if (have && cont.isActive) { sm.unregisterListener(this); cont.resume(Unit) }
                    }
                    override fun onAccuracyChanged(s: Sensor?, a: Int) {}
                }
                listOfNotNull(prox, light, acc).forEach { sm.registerListener(l, it, SensorManager.SENSOR_DELAY_FASTEST) }
                cont.invokeOnCancellation { sm.unregisterListener(l) }
            }
        }
        val zz = z
        return Reading(near, lux, faceDown = zz != null && zz < -7.5f, flat = zz != null && kotlin.math.abs(zz) > 9f && tilt < 1.5f)
    }

    private fun isNight(c: Context): Boolean {
        val cal = Calendar.getInstance()
        val now = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val night = AutoPrefs.nightTime(c)
        val wake = AutoPrefs.wakeTime(c)
        return if (night > wake) now >= night || now < wake else now in night until wake
    }

    private fun inMeeting(c: Context): Boolean = runCatching {
        if (ContextCompat.checkSelfPermission(c, Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) return false
        val now = System.currentTimeMillis()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            android.content.ContentUris.appendId(it, now); android.content.ContentUris.appendId(it, now + 1)
        }.build()
        c.contentResolver.query(
            uri, arrayOf(CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.AVAILABILITY),
            null, null, null
        )?.use { cur ->
            while (cur.moveToNext()) {
                if (cur.getInt(0) == 0 && cur.getInt(1) == CalendarContract.Events.AVAILABILITY_BUSY) return true
            }
        }
        false
    }.getOrDefault(false)

    // ---------------------------------------------------------------- vibrations

    private fun vibrator(c: Context): Vibrator? =
        (c.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator

    /** True if this phone can vibrate at different strengths (otherwise rhythm and length carry the meaning). */
    fun hasStrength(c: Context) = vibrator(c)?.hasAmplitudeControl() == true

    /** The rhythm for a level: Cortana light and quick, Chief heavier and longer. */
    fun pattern(level: Level, persona: Persona): Pair<LongArray, IntArray>? {
        val (t, a) = when (level) {
            Level.LOW -> return null
            Level.NORMAL -> longArrayOf(0, 45, 130, 45) to intArrayOf(0, 110, 0, 110)
            Level.IMPORTANT -> longArrayOf(0, 90, 110, 90, 110, 90) to intArrayOf(0, 190, 0, 190, 0, 190)
            Level.URGENT -> longArrayOf(0, 450, 150, 130, 150, 450) to intArrayOf(0, 255, 0, 255, 0, 255)
        }
        return if (persona == Persona.CHIEF) {
            LongArray(t.size) { i -> if (i % 2 == 1) (t[i] * 1.4).toLong() else t[i] } to IntArray(a.size) { i -> if (a[i] == 0) 0 else minOf(255, a[i] + 50) }
        } else {
            t to IntArray(a.size) { i -> (a[i] * 0.8).toInt() }
        }
    }

    fun vibrate(c: Context, level: Level, persona: Persona) {
        val v = vibrator(c) ?: return
        val (t, a) = pattern(level, persona) ?: return
        val effect = if (v.hasAmplitudeControl()) VibrationEffect.createWaveform(t, a, -1) else VibrationEffect.createWaveform(t, -1)
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) v.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_NOTIFICATION))
            else @Suppress("DEPRECATION") v.vibrate(
                effect, android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION).build()
            )
        }
    }

    // ---------------------------------------------------------------- deciding

    /**
     * Tells you about something. Post the notification silently when this returns true: Spartan makes the sound,
     * vibration or speech itself. Returns false when Discretion is off (post it as before).
     */
    fun alert(
        c: Context, source: String, base: Level, title: String, text: String,
        persona: Persona = Persona.CORTANA, sfx: Sfx = Sfx.NUDGE, say: String? = null,
    ): Boolean {
        if (!on(c)) return false
        val ctx = c.applicationContext
        scope.launch { runCatching { decide(ctx, source, base, title, text, persona, sfx, say) } }
        return true
    }

    private suspend fun decide(c: Context, source: String, base: Level, title: String, text: String, persona: Persona, sfx: Sfx, say: String?) {
        val level = learnedLevel(c, source, base)
        val s = sense(c)
        val now = System.currentTimeMillis()
        val quiet = s.quietUntil > now
        // the minimum level that may interrupt right now
        val floor = when {
            quiet -> quietAllows(c)
            s.dnd || s.meeting || s.place == Place.FACE_DOWN -> Level.URGENT
            s.night -> Level.URGENT
            else -> Level.NORMAL
        }
        val canInterrupt = level >= floor
        val silentPhone = s.ringer == AudioManager.RINGER_MODE_SILENT
        val speech = say ?: "$title. $text"

        var buzz = false
        var sound = false
        var speak = false
        if (canInterrupt) {
            when {
                s.driving -> speak = level >= Level.IMPORTANT
                s.earbuds -> { speak = level >= Level.IMPORTANT && !s.meeting; buzz = !speak }
                s.place == Place.POCKET -> buzz = true
                s.place == Place.HAND -> { sound = !silentPhone && s.ringer == AudioManager.RINGER_MODE_NORMAL; buzz = true; speak = level == Level.URGENT && sound }
                else -> { buzz = true; sound = level >= Level.IMPORTANT && s.ringer == AudioManager.RINGER_MODE_NORMAL; speak = level == Level.URGENT && sound && !s.night }
            }
            if (silentPhone && level < Level.URGENT) { buzz = false; sound = false }
            // don't nag: ordinary things vibrate at most 4 times an hour
            if (buzz && level == Level.NORMAL && recentBuzzes(c) >= 4) buzz = false
        }

        val actions = mutableListOf<String>()
        if (buzz) { vibrate(c, level, persona); markBuzz(c); actions += "vibrated (${level.label.lowercase()})" }
        if (sound) { SpartanApp.instance.sounds.play(sfx, 0.6f); actions += "sound" }
        if (speak) {
            actions += "spoke"
            runCatching {
                val app = SpartanApp.instance
                WakeWord.pausedWhile { app.voice.speak(persona, speech.take(300), app.settings.current().voice) }
            }
        }
        if (!canInterrupt || (!speak && level >= Level.NORMAL)) { hold(c, title, level, persona); actions += "saved for when you unlock" }
        if (actions.isEmpty()) actions += "silent"
        delivered(c, source)
        log(c, Decision(now, title, level, s.describe(), actions.joinToString(", ")))

        // urgent and still unseen after 30 s: once more
        if (buzz && level == Level.URGENT) {
            delay(30_000)
            val pm = c.getSystemService(PowerManager::class.java)
            if (!pm.isInteractive) vibrate(c, level, persona)
        }
    }

    // ---------------------------------------------------------------- learning

    private fun stats(c: Context): JSONObject = runCatching { JSONObject(p(c).getString("stats", "{}")!!) }.getOrDefault(JSONObject())

    /** The level a source has earned from how you respond to it. */
    fun learnedLevel(c: Context, source: String, base: Level): Level {
        val o = stats(c).optJSONObject(source) ?: return base
        val sent = o.optInt("sent"); val acted = o.optInt("acted")
        var lvl = base.ordinal
        if (sent >= 8 && acted.toDouble() / sent < 0.15) lvl -= 1
        if (sent >= 5 && acted.toDouble() / sent > 0.7) lvl += 1
        // a run of the same alert: something is going on
        val burst = o.optJSONArray("recent")?.let { a -> (0 until a.length()).count { System.currentTimeMillis() - a.optLong(it) < 30 * 60_000L } } ?: 0
        if (burst >= 3) lvl += 1
        val cap = if (base == Level.URGENT) Level.URGENT.ordinal else Level.IMPORTANT.ordinal
        // security and money-leaving alerts are never quietened below Important
        val min = if (base == Level.URGENT) Level.IMPORTANT.ordinal else Level.LOW.ordinal
        return Level.entries[lvl.coerceIn(min, cap)]
    }

    private fun delivered(c: Context, source: String) {
        val all = stats(c)
        val o = all.optJSONObject(source) ?: JSONObject()
        o.put("sent", (o.optInt("sent") + 1).coerceAtMost(40))
        if (o.optInt("sent") >= 40) o.put("acted", (o.optInt("acted") * 0.9).toInt()).put("sent", 36)
        val r = o.optJSONArray("recent") ?: JSONArray()
        val keep = JSONArray().apply { (maxOf(0, r.length() - 5) until r.length()).forEach { put(r.optLong(it)) }; put(System.currentTimeMillis()) }
        o.put("recent", keep)
        all.put(source, o)
        p(c).edit().putString("stats", all.toString()).putString("last_source", source).putLong("last_at", System.currentTimeMillis()).apply()
    }

    /** Spartan was opened: the most recent alert (within 10 minutes) gets the credit for being acted on. */
    fun opened(c: Context) {
        val src = p(c).getString("last_source", null) ?: return
        if (System.currentTimeMillis() - p(c).getLong("last_at", 0) > 10 * 60_000L) return
        val all = stats(c)
        val o = all.optJSONObject(src) ?: return
        o.put("acted", minOf(o.optInt("acted") + 1, o.optInt("sent")))
        all.put(src, o)
        p(c).edit().putString("stats", all.toString()).remove("last_source").apply()
    }

    /** What it has learned, for the panel: source → (sent, acted). */
    fun learned(c: Context): List<Triple<String, Int, Int>> {
        val o = stats(c)
        return o.keys().asSequence().map { k -> val s = o.getJSONObject(k); Triple(k, s.optInt("sent"), s.optInt("acted")) }.toList()
    }

    fun resetLearning(c: Context) = p(c).edit().remove("stats").apply()

    // ---------------------------------------------------------------- rate limit

    private fun recentBuzzes(c: Context): Int =
        p(c).getString("buzzes", "").orEmpty().split(',').mapNotNull { it.toLongOrNull() }.count { System.currentTimeMillis() - it < 3_600_000L }

    private fun markBuzz(c: Context) {
        val now = System.currentTimeMillis()
        val keep = p(c).getString("buzzes", "").orEmpty().split(',').mapNotNull { it.toLongOrNull() }.filter { now - it < 3_600_000L }
        p(c).edit().putString("buzzes", (keep + now).takeLast(20).joinToString(",")).apply()
    }

    // ---------------------------------------------------------------- held until you unlock

    private fun hold(c: Context, title: String, level: Level, persona: Persona) {
        val a = runCatching { JSONArray(p(c).getString("held", "[]")) }.getOrDefault(JSONArray())
        a.put(JSONObject().put("t", title).put("l", level.name).put("p", persona.name).put("at", System.currentTimeMillis()))
        val out = JSONArray().apply { (maxOf(0, a.length() - 12) until a.length()).forEach { put(a.get(it)) } }
        p(c).edit().putString("held", out.toString()).apply()
    }

    /**
     * You unlocked the phone: a short catch-up on what waited. Spoken in your ear with earbuds; with the phone in
     * your hand only when something Important waited (otherwise a light tap and it's in the notifications).
     */
    fun unlocked(c: Context) {
        if (!on(c)) return
        val ctx = c.applicationContext
        val a = runCatching { JSONArray(p(ctx).getString("held", "[]")) }.getOrDefault(JSONArray())
        p(ctx).edit().putString("held", "[]").apply()
        val items = (0 until a.length()).map { a.getJSONObject(it) }.filter { System.currentTimeMillis() - it.optLong("at") < 8 * 3_600_000L }
        if (items.isEmpty()) return
        scope.launch {
            delay(1500)
            val s = sense(ctx)
            if (s.quietUntil > System.currentTimeMillis() || s.meeting || s.dnd) return@launch
            val top = items.sortedByDescending { runCatching { Level.valueOf(it.optString("l")).ordinal }.getOrDefault(0) }
            val important = top.any { it.optString("l") == Level.IMPORTANT.name || it.optString("l") == Level.URGENT.name }
            val persona = if (top.first().optString("p") == Persona.CHIEF.name) Persona.CHIEF else Persona.CORTANA
            val n = items.size
            val line = (if (n == 1) "One thing while you were away: " else "$n things while you were away: ") +
                top.take(3).joinToString("; ") { it.optString("t") } + "."
            if ((s.earbuds || (important && s.ringer == AudioManager.RINGER_MODE_NORMAL)) && !s.night) {
                runCatching {
                    val app = SpartanApp.instance
                    WakeWord.pausedWhile { app.voice.speak(persona, line, app.settings.current().voice) }
                }
                log(ctx, Decision(System.currentTimeMillis(), "Catch-up ($n)", Level.NORMAL, s.describe(), "spoke the catch-up"))
            } else {
                vibrate(ctx, Level.NORMAL, persona)
                log(ctx, Decision(System.currentTimeMillis(), "Catch-up ($n)", Level.NORMAL, s.describe(), "light tap; see notifications"))
            }
        }
    }

    // ---------------------------------------------------------------- log

    private val _log = MutableStateFlow<List<Decision>>(emptyList())
    val log: StateFlow<List<Decision>> = _log

    private fun log(c: Context, d: Decision) {
        val a = runCatching { JSONArray(p(c).getString("log", "[]")) }.getOrDefault(JSONArray())
        a.put(JSONObject().put("at", d.at).put("t", d.title).put("l", d.level.name).put("s", d.situation).put("a", d.action))
        val out = JSONArray().apply { (maxOf(0, a.length() - 15) until a.length()).forEach { put(a.get(it)) } }
        p(c).edit().putString("log", out.toString()).apply()
        _log.value = decisions(c)
    }

    fun decisions(c: Context): List<Decision> = runCatching {
        val a = JSONArray(p(c).getString("log", "[]"))
        (0 until a.length()).map { a.getJSONObject(it) }.map {
            Decision(it.optLong("at"), it.optString("t"), runCatching { Level.valueOf(it.optString("l")) }.getOrDefault(Level.NORMAL), it.optString("s"), it.optString("a"))
        }.reversed()
    }.getOrDefault(emptyList())
}
