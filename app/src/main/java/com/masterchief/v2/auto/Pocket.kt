package com.masterchief.v2.auto

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * In a pocket or bag Spartan doesn't speak up by itself, where others would hear a reminder or a name: it vibrates, and
 * the notification is there as always. With earbuds in, it speaks in the user's ear. Asked something, it answers out loud
 * as usual. The sensors are only looked at for a moment, when there is something to say.
 */
internal object Pocket {
    private fun p(c: Context) = c.getSharedPreferences("pocket", 0)
    fun on(c: Context) = p(c).getBoolean("on", true)
    fun setOn(c: Context, v: Boolean) = p(c).edit().putBoolean("on", v).apply()

    /**
     * True: say it. False: the phone is in a pocket (and has vibrated, unless [quiet]). Anything unclear means it's said, as before.
     * [asked]: the user set this to be read out at this time, so a phone lying still in a dark room isn't taken for one in a pocket.
     */
    suspend fun maySpeak(c: Context, quiet: Boolean = false, asked: Boolean = false): Boolean {
        val how = try {
            if (!on(c) || AutoPrefs.driving(c)) PocketRules.How.SPEAK
            else PocketRules.how(true, read(c).let { PocketRules.inPocket(it) && !(asked && PocketRules.lyingStill(it)) }, earbuds(c), false)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { PocketRules.How.SPEAK }
        if (how == PocketRules.How.VIBRATE && !quiet) vibrate(c)
        return how == PocketRules.How.SPEAK
    }

    private suspend fun read(c: Context): PocketRules.Reading {
        val screenOn = c.getSystemService(PowerManager::class.java).isInteractive
        val sm = c.getSystemService(SensorManager::class.java)
        var near: Boolean? = null; var lux: Float? = null; var z: Float? = null
        var low = Float.MAX_VALUE; var high = 0f
        val l = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                when (e.sensor.type) {
                    Sensor.TYPE_PROXIMITY -> near = e.values[0] < minOf(e.sensor.maximumRange, 5f)
                    Sensor.TYPE_LIGHT -> lux = e.values[0]
                    Sensor.TYPE_ACCELEROMETER -> {
                        z = e.values[2]
                        val a = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2])
                        low = minOf(low, a); high = maxOf(high, a)
                    }
                }
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        val main = Handler(Looper.getMainLooper())
        try {
            for (t in intArrayOf(Sensor.TYPE_PROXIMITY, Sensor.TYPE_LIGHT, Sensor.TYPE_ACCELEROMETER))
                sm.getDefaultSensor(t)?.let { sm.registerListener(l, it, SensorManager.SENSOR_DELAY_GAME, main) }
            delay(900)
        } finally {
            sm.unregisterListener(l)
        }
        return PocketRules.Reading(screenOn, near, lux, z, moving = high > 0f && abs(high - low) > 0.5f)
    }

    private fun earbuds(c: Context): Boolean = c.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
        when (it.type) {
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLE_HEADSET -> true
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> PocketRules.isEarbud(it.productName?.toString().orEmpty())
            else -> false
        }
    }

    /** On silent, vibrate or Do Not Disturb, Spartan doesn't speak up by itself either. */
    fun hush(c: Context) = p(c).getBoolean("hush", true)
    fun setHush(c: Context, v: Boolean) = p(c).edit().putBoolean("hush", v).apply()

    private fun silent(c: Context) = hush(c) && c.getSystemService(AudioManager::class.java).ringerMode != AudioManager.RINGER_MODE_NORMAL
    private fun dnd(c: Context) = hush(c) && c.getSystemService(NotificationManager::class.java).currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL
    /** Speaking would reach nobody. */
    fun mute(c: Context) = com.masterchief.v2.voice.MicRoute.usage() == android.media.AudioAttributes.USAGE_ASSISTANT &&
        c.getSystemService(AudioManager::class.java).getStreamVolume(AudioManager.STREAM_MUSIC) == 0
    /** The same person rang twice while the phone keeps quiet: that may be an emergency. */
    fun rangTwice(c: Context) { if (hush(c) && (dnd(c) || c.getSystemService(AudioManager::class.java).ringerMode == AudioManager.RINGER_MODE_SILENT)) buzz(c, Buzzes.Kind.URGENT) }

    /** On silent with nothing in the ear, and not driving: nothing is read out by itself. */
    fun quietNow(c: Context) = silent(c) && !AutoPrefs.driving(c) && !earbuds(c)

    /**
     * Buzzes as this deserves here and now, and says whether to speak too. [note]: its notification; while that is still there, something
     * that matters and could only be felt buzzes again.
     */
    suspend fun tell(c: Context, what: PocketRules.Weight, note: Int): Boolean {
        val driving = AutoPrefs.driving(c); val ears = earbuds(c)
        // looked at first: buzzing would muddle the sensors
        val pocket = !driving && try { PocketRules.inPocket(read(c)) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { false }
        val plan = PocketRules.plan(what, PocketRules.how(on(c), pocket, ears, driving), silent(c), dnd(c), mute(c), ears, driving)
        plan.buzz?.let { buzz(c, it) }
        if (plan.again) { if (!pocket) light(c); buzzLater(c, note, 1, plan.buzz ?: Buzzes.Kind.URGENT) }
        return plan.speak
    }

    private const val AGAIN = 5 * 60_000L
    private fun buzzLater(c: Context, note: Int, times: Int, kind: Buzzes.Kind) = Alarms.exact(c, System.currentTimeMillis() + AGAIN, PendingIntent.getBroadcast(
        c, note, Intent(c, AutoReceiver::class.java).setAction(AutoReceiver.ACTION_BUZZ).putExtra("note", note).putExtra("times", times).putExtra("kind", kind.name),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    ))

    /** Three buzzes at most, and none once its notification has been opened or cleared. */
    suspend fun buzzAgain(c: Context, note: Int, times: Int, kind: Buzzes.Kind) {
        if (c.getSystemService(NotificationManager::class.java).activeNotifications.none { it.id == note }) return
        val pocket = runCatching { PocketRules.inPocket(read(c)) }.getOrDefault(true)
        buzz(c, kind)
        if (!pocket) light(c)
        if (times < 2) buzzLater(c, note, times + 1, kind)
    }

    /** Lights the screen for a moment, so the notification can be seen. */
    @Suppress("DEPRECATION")
    private fun light(c: Context) {
        val pm = c.getSystemService(PowerManager::class.java)
        if (!pm.isInteractive) runCatching { pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "spartan:look").acquire(6_000) }
    }

    /** Spartan has something for you. */
    fun vibrate(c: Context) { buzz(c, Buzzes.Kind.REMINDER) }

    /** Plays the pattern the user has for this and returns how long it takes. [twice]: from somebody who matters to them. */
    fun buzz(c: Context, kind: Buzzes.Kind, twice: Boolean = false): Long {
        val once = Incoming.beat(c, kind).ms
        if (once.isEmpty()) return 0
        val beat = if (twice) once + longArrayOf(500) + once.drop(1) else once
        val v = c.getSystemService(VibratorManager::class.java)?.defaultVibrator ?: return 0
        val e = VibrationEffect.createWaveform(beat, -1)
        // without a purpose, Android drops vibrations asked for in the background; only an alarm's gets through on silent
        if (Build.VERSION.SDK_INT >= 33) v.vibrate(e, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
        else @Suppress("DEPRECATION") v.vibrate(e, android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_ALARM).build())
        return beat.sum()
    }

    /** The "Test it" button: time to put the phone away, then what it would do there, and what the sensors said. */
    suspend fun test(c: Context): String {
        val wake = c.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "spartan:pocket")
        wake.acquire(20_000)
        try {
            delay(10_000)
            val r = read(c)
            val pocket = PocketRules.inPocket(r); val ears = earbuds(c)
            if (pocket) vibrate(c)
            return (if (r.screenOn) "The screen was on, so it counted as in your hand. Lock the phone, then put it away."
            else if (pocket && ears) "In your pocket, with earbuds in: Spartan would speak in your ear."
            else if (pocket) "In your pocket: Spartan would vibrate and not speak."
            else "Not in a pocket: Spartan would speak.") +
                "\nSensors: ${when (r.near) { true -> "covered"; false -> "not covered"; null -> "no cover reading" }}, " +
                "${r.lux?.let { "light ${it.toInt()}" } ?: "no light reading"}, ${r.z?.let { "tilt ${it.toInt()}" } ?: "no tilt reading"}, ${if (r.moving) "moving" else "still"}"
        } finally {
            if (wake.isHeld) wake.release()
        }
    }
}
