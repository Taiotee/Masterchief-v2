package com.masterchief.v2.auto

import android.content.Context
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

    /** Two firm pulses: Spartan has something for you. */
    /** [urgent]: longer, and it counts as an alarm, so a silent phone still does it. */
    fun vibrate(c: Context, urgent: Boolean = false) {
        val v = c.getSystemService(VibratorManager::class.java)?.defaultVibrator ?: return
        val e = VibrationEffect.createWaveform(if (urgent) longArrayOf(0, 700, 250, 700, 250, 700) else longArrayOf(0, 350, 180, 350), -1)
        // without a purpose, Android drops vibrations asked for in the background
        if (Build.VERSION.SDK_INT >= 33) v.vibrate(e, VibrationAttributes.createForUsage(if (urgent) VibrationAttributes.USAGE_ALARM else VibrationAttributes.USAGE_NOTIFICATION))
        else @Suppress("DEPRECATION") v.vibrate(e, android.media.AudioAttributes.Builder().setUsage(if (urgent) android.media.AudioAttributes.USAGE_ALARM else android.media.AudioAttributes.USAGE_NOTIFICATION).build())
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
