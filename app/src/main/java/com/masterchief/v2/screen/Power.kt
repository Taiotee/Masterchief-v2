package com.masterchief.v2.screen

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import com.masterchief.v2.R
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.conversation.Persona
import com.masterchief.v2.sound.Sfx
import com.masterchief.v2.sound.Tones
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Power off / restart through the phone's own power menu (opened and operated by the screen-control service:
 * Android doesn't let ordinary apps switch the phone off directly). Turning the phone ON at a time is done with
 * ColorOS's built-in "Scheduled power on/off" setting, because only the system can do that.
 */
object Power {
    private val offRe = Regex("^(power off|power-off|shut ?down|turn off|switch off|关机|apagar|desligar|éteindre|ausschalten|spegni|выключить)$", RegexOption.IGNORE_CASE)
    private val restartRe = Regex("^(restart|reboot|重启|重新启动|reiniciar|redémarrer|neu ?starten|riavvia|перезагрузить)$", RegexOption.IGNORE_CASE)
    private val slideRe = Regex("slide|swipe|drag|滑动|deslize|desliza|glisser", RegexOption.IGNORE_CASE)
    private val passwordRe = Regex("password|passcode|enter (your )?pin|verify|密码|contraseña|senha", RegexOption.IGNORE_CASE)

    private const val PREFS = "power"
    private const val CH = "power"

    // ------------------------------------------------------------------ now

    /** Power off (or restart) right now. Speaks a short goodbye first, because there's no reply afterwards. */
    suspend fun now(c: Context, restart: Boolean): String {
        val s = ScreenControl.instance ?: return SendFlow.NO_ACCESS
        val what = if (restart) "restart" else "power off"
        runCatching {
            SpartanApp.instance.sounds.play(Sfx.SESSION_END)
            withTimeoutOrNull(4000) {
                SpartanApp.instance.voice.speak(Persona.CORTANA, if (restart) "Restarting. Back in a minute." else "Powering down. See you soon.",
                    SpartanApp.instance.settings.current().voice)
            }
        }
        if (!s.openPowerMenu()) return "Couldn't open the power menu. Hold the power button and tap ${what.replaceFirstChar { it.uppercase() }} yourself."
        delay(1200)
        val want = if (restart) restartRe else offRe
        var acted = false
        for (round in 0 until 4) {
            val nodes = s.systemNodes()
            val labels = nodes.map { it to s.labelOfNode(it) }.filter { it.second.isNotBlank() }
            if (acted && labels.any { passwordRe.containsMatchIn(it.second) }) {
                return "The phone is asking for your lock-screen password before it will $what (ColorOS “Require password to power off”). " +
                    "Enter it on the screen yourself — I can't type passwords."
            }
            // A slider such as "Slide down to power off"
            val slide = labels.firstOrNull { (_, l) -> slideRe.containsMatchIn(l) && (if (restart) Regex("restart|reboot", RegexOption.IGNORE_CASE) else Regex("off|shut", RegexOption.IGNORE_CASE)).containsMatchIn(l) }
            if (slide != null) {
                val l = slide.second
                val dir = when {
                    Regex("\\bup\\b|上", RegexOption.IGNORE_CASE).containsMatchIn(l) -> "up"
                    Regex("left", RegexOption.IGNORE_CASE).containsMatchIn(l) -> "left"
                    Regex("right", RegexOption.IGNORE_CASE).containsMatchIn(l) -> "right"
                    else -> "down"
                }
                s.dragNode(slide.first, dir); acted = true; delay(2500)
                continue
            }
            // A button labelled exactly "Power off" / "Restart" (or "Tap to power off")
            val btn = labels.firstOrNull { (_, l) -> want.matches(l) }?.first
                ?: labels.firstOrNull { (_, l) -> l.length < 30 && Regex("tap|press|click", RegexOption.IGNORE_CASE).containsMatchIn(l) && want.containsMatchIn(l.substringAfter(" to ")) }?.first
                ?: labels.firstOrNull { (_, l) -> l.length < 24 && want.containsMatchIn(l) }?.first
            if (btn != null) { s.clickNode(btn); acted = true; delay(1800); continue }
            if (!acted && round >= 1) {
                // Nothing readable: look at the screen.
                if (visionAct(s, restart)) { acted = true; delay(2500); continue }
            }
            if (acted) break
            delay(700)
        }
        // Still alive: the phone didn't go down.
        return if (acted) "I pressed ${what.replaceFirstChar { it.uppercase() }} in the power menu but the phone is still on — it may need one more confirmation. " +
            "Look at the screen and finish it, or tell me what it shows."
        else "The power menu is open but I couldn't find the ${what.replaceFirstChar { it.uppercase() }} button. Tap it yourself."
    }

    private suspend fun visionAct(s: ScreenControl, restart: Boolean): Boolean {
        val jpeg = s.screenshot() ?: return false
        val q = "This is a phone screenshot of the power menu. Find the control that will ${if (restart) "RESTART" else "POWER OFF (shut down)"} the phone. " +
            "Reply with ONLY JSON: {\"x\": <0-1 fraction of width>, \"y\": <0-1 fraction of height>, \"kind\": \"button\" or \"slider\", " +
            "\"direction\": \"down\"|\"up\"|\"left\"|\"right\" (for a slider)} or {\"none\": true}."
        val r = runCatching { SpartanApp.instance.router.vision(q, jpeg) }.getOrNull() ?: return false
        val x = Regex("\"x\"\\s*:\\s*([0-9.]+)").find(r)?.groupValues?.get(1)?.toFloatOrNull() ?: return false
        val y = Regex("\"y\"\\s*:\\s*([0-9.]+)").find(r)?.groupValues?.get(1)?.toFloatOrNull() ?: return false
        if (x !in 0.01f..0.99f || y !in 0.01f..0.99f) return false
        return if (r.contains("slider")) s.dragDisplayFraction(x, y, Regex("\"direction\"\\s*:\\s*\"(\\w+)\"").find(r)?.groupValues?.get(1) ?: "down")
        else s.tapDisplayFraction(x, y)
    }

    // ------------------------------------------------------------------ later (one-off)

    private fun pi(c: Context, action: String) = PendingIntent.getBroadcast(
        c, if (action == ACTION_CANCEL) 7302 else 7301, Intent(c, PowerReceiver::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /** Powers off (or restarts) once at [at]. A 20-second warning with Cancel comes first. */
    fun later(c: Context, at: Long, restart: Boolean): String {
        if (ScreenControl.instance == null) return SendFlow.NO_ACCESS
        c.getSharedPreferences(PREFS, 0).edit().putLong("at", at).putBoolean("restart", restart).apply()
        com.masterchief.v2.auto.Alarms.exact(c, at, pi(c, ACTION_FIRE))
        val t = SimpleDateFormat("EEE HH:mm", Locale.getDefault()).format(Date(at))
        return "Done — the phone will ${if (restart) "restart" else "power off"} at $t (with a 20-second warning you can cancel). " +
            "Screen control must still be on then."
    }

    fun pending(c: Context): String? = c.getSharedPreferences(PREFS, 0).let { p ->
        val at = p.getLong("at", 0)
        if (at > System.currentTimeMillis()) (if (p.getBoolean("restart", false)) "Restart" else "Power off") + " at " +
            SimpleDateFormat("EEE HH:mm", Locale.getDefault()).format(Date(at)) else null
    }

    fun cancel(c: Context): String {
        val had = pending(c)
        c.getSharedPreferences(PREFS, 0).edit().putLong("at", 0).apply()
        c.getSystemService(AlarmManager::class.java).cancel(pi(c, ACTION_FIRE))
        cancelled = true
        c.getSystemService(NotificationManager::class.java).cancel(NOTE_ID)
        return if (had != null) "Cancelled: $had." else "Nothing was scheduled."
    }

    @Volatile private var cancelled = false

    internal fun fire(c: Context) {
        val p = c.getSharedPreferences(PREFS, 0)
        if (p.getLong("at", 0) == 0L) return
        val restart = p.getBoolean("restart", false)
        p.edit().putLong("at", 0).apply()
        cancelled = false
        val ch = Tones.channel(c, CH, "Power off warnings", NotificationManager.IMPORTANCE_HIGH, Sfx.NUDGE)
        c.getSystemService(NotificationManager::class.java).notify(
            NOTE_ID,
            NotificationCompat.Builder(c, ch).setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle(if (restart) "Restarting in 20 seconds" else "Powering off in 20 seconds")
                .setContentText("Tap Cancel to keep the phone on.").setPriority(NotificationCompat.PRIORITY_HIGH)
                .addAction(0, "Cancel", pi(c, ACTION_CANCEL)).setAutoCancel(true).build()
        )
        CoroutineScope(SupervisorJob() + Dispatchers.Main).launch {
            delay(20_000)
            c.getSystemService(NotificationManager::class.java).cancel(NOTE_ID)
            if (!cancelled) now(c, restart)
        }
    }

    // ------------------------------------------------------------------ scheduled power on (system feature)

    private val scheduleRe = Regex("(schedul|timing|timed|timer|auto).{0,12}(power|boot|onoff|on_off|shutdown)|(power|boot).{0,12}(schedul|timing|timer|onoff)", RegexOption.IGNORE_CASE)

    /** Finds the phone maker's "Scheduled power on/off" screen, if it can be opened directly. */
    fun scheduleScreen(c: Context): ComponentName? {
        val pm = c.packageManager
        val pkgs = runCatching { pm.getInstalledPackages(0).map { it.packageName } }.getOrDefault(emptyList())
            .filter { p -> listOf("com.coloros", "com.oplus", "com.oppo", "com.heytap", "com.android.settings", "com.realme", "com.oneplus").any { p.startsWith(it) } }
        for (p in pkgs) {
            val acts = runCatching { pm.getPackageInfo(p, PackageManager.GET_ACTIVITIES).activities }.getOrNull() ?: continue
            acts.firstOrNull { it.exported && scheduleRe.containsMatchIn(it.name) && !it.name.contains("Receiver") }?.let { return ComponentName(p, it.name) }
        }
        return null
    }

    /**
     * Opens the Scheduled power on/off screen and tells the operator how to fill it in with the screen tools.
     */
    fun openSchedule(c: Context, onTime: String?, offTime: String?, days: String?): String {
        val target = scheduleScreen(c)
        val opened = target?.let { cn ->
            runCatching { c.startActivity(Intent().setComponent(cn).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }.getOrDefault(false)
        } ?: false
        if (!opened) runCatching { c.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        val want = listOfNotNull(onTime?.let { "power ON at $it" }, offTime?.let { "power OFF at $it" }).joinToString(" and ").ifEmpty { "the times the user wants" }
        return (if (opened) "The phone's Scheduled power on/off screen is open. "
        else "Opened Settings. On this phone it's under Settings → Additional settings → Scheduled power on/off (or search Settings for “Scheduled power”). Navigate there first. ") +
            "Now set $want" + (days?.let { ", repeating $it" } ?: "") + " with your screen tools: read_screen; switch ON the “Scheduled power on” / " +
            "“Scheduled power off” toggles as needed; tap the time to open the picker and set hours and minutes (scroll the wheels or type), " +
            "tap OK; set Repeat days; then read_screen again to confirm the times shown. Only Android itself can switch a phone ON — " +
            "this setting is how. If this phone has no such setting, tell the user; a scheduled power-OFF can still be done with power_off (at)."
    }

    const val ACTION_FIRE = "com.masterchief.v2.POWER_FIRE"
    const val ACTION_CANCEL = "com.masterchief.v2.POWER_CANCEL"
    private const val NOTE_ID = 56001

    /** "23:00", "11pm", "in 30 minutes" → time in millis. */
    fun parseAt(s: String): Long? {
        val t = s.trim().lowercase()
        Regex("in\\s+(\\d+)\\s*(min|minute|minutes|m|hour|hours|h)").find(t)?.let { m ->
            val n = m.groupValues[1].toLong()
            return System.currentTimeMillis() + if (m.groupValues[2].startsWith("h")) n * 3_600_000 else n * 60_000
        }
        val m = Regex("(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?").find(t) ?: return null
        var h = m.groupValues[1].toInt()
        val min = m.groupValues[2].ifEmpty { "0" }.toInt()
        when (m.groupValues[3]) { "pm" -> if (h < 12) h += 12; "am" -> if (h == 12) h = 0 }
        if (h > 23 || min > 59) return null
        val cal = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, min); set(Calendar.SECOND, 0) }
        if (cal.timeInMillis <= System.currentTimeMillis()) cal.add(Calendar.DAY_OF_YEAR, 1)
        return cal.timeInMillis
    }
}

class PowerReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        when (intent.action) {
            Power.ACTION_FIRE -> Power.fire(c.applicationContext)
            Power.ACTION_CANCEL -> Power.cancel(c.applicationContext)
        }
    }
}
