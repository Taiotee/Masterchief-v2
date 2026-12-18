package com.masterchief.v2.auto

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.masterchief.v2.R
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.overlay.FloatingBubbleService
import com.masterchief.v2.screen.ScreenControl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Keeps Spartan OS alive across restarts: starts the wake word / floating icons by itself after the phone
 * reboots (from the boot broadcast, or from whichever part of Spartan the phone wakes first), brings screen
 * control back, and remembers what happened so Systems can show it.
 */
object Presence {
    private const val PREFS = "presence"
    private const val NOTE_ID = 57110
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** When the phone last started (wall clock). */
    fun bootTime(): Long = System.currentTimeMillis() - SystemClock.elapsedRealtime()

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, 0)

    /**
     * Called by everything the phone can start without the user: the boot broadcast, the notification listener,
     * screen control and background jobs. The first call after a restart brings Spartan fully online.
     */
    fun ensure(c: Context, from: String) {
        val ctx = c.applicationContext
        val p = prefs(ctx)
        val firstThisBoot = p.getLong("auto_at", 0) < bootTime()
        if (firstThisBoot) p.edit().putLong("auto_at", System.currentTimeMillis()).putString("auto_from", from).apply()
        scope.launch {
            ScreenAccess.restore(ctx)
            startPresence(ctx, boot = firstThisBoot)
            if (firstThisBoot) {
                delay(120_000)   // give the phone time to reconnect its services
                ScreenAccess.checkAfterRestart(ctx)
            }
        }
    }

    /** Starts the always-on service (after an update, or when Spartan is opened). */
    fun start(c: Context) { val ctx = c.applicationContext; scope.launch { startPresence(ctx, boot = false) } }

    /** Starts the always-on service if the wake word or the floating icons are on. */
    suspend fun startPresence(ctx: Context, boot: Boolean) {
        val s = runCatching { SpartanApp.instance.settings.current() }.getOrNull() ?: return
        val mic = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val wanted = (s.voice.wakeWord && mic) || (s.overlayOn && Settings.canDrawOverlays(ctx))
        if (!wanted) return
        runCatching { FloatingBubbleService.start(ctx, boot) }
            .onSuccess { prefs(ctx).edit().remove("start_error").apply() }
            .onFailure { prefs(ctx).edit().putString("start_error", it.message ?: it.javaClass.simpleName).apply() }
    }

    /** What happened after the last restart, for Systems. */
    data class Report(val restartedAt: Long, val startedAt: Long?, val from: String?, val error: String?)

    fun report(c: Context): Report {
        val p = prefs(c)
        val at = p.getLong("auto_at", 0)
        val boot = bootTime()
        return Report(boot, at.takeIf { it >= boot }, p.getString("auto_from", null).takeIf { at >= boot }, p.getString("start_error", null))
    }

    /** ColorOS / OPPO: the page where an app is allowed to start by itself. Falls back to the app's own settings page. */
    fun openAutoLaunch(c: Context) {
        val tries = listOf(
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
            ComponentName("com.oplus.safecenter", "com.oplus.safecenter.startupapp.StartupAppListActivity"),
            ComponentName("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"),
        )
        for (cn in tries) {
            if (runCatching { c.startActivity(Intent().setComponent(cn).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) return
        }
        openAppSettings(c)
    }

    fun openAppSettings(c: Context) {
        runCatching {
            c.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${c.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    internal fun notify(c: Context, title: String, text: String, open: Intent) {
        if (ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val cid = com.masterchief.v2.sound.Tones.channel(
            c, "spartan_restart", "After a restart", NotificationManager.IMPORTANCE_HIGH, com.masterchief.v2.sound.Sfx.NUDGE
        )
        val pi = PendingIntent.getActivity(c, NOTE_ID, open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        c.getSystemService(NotificationManager::class.java).notify(
            NOTE_ID,
            NotificationCompat.Builder(c, cid).setSmallIcon(R.drawable.ic_launcher_foreground)
                .setSilent(com.masterchief.v2.auto.Discretion.alert(c, "system", com.masterchief.v2.auto.Discretion.Level.IMPORTANT, title, text, com.masterchief.v2.conversation.Persona.CHIEF, say = title))
                .setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(pi).setAutoCancel(true).build()
        )
    }
}

/**
 * Keeps screen control (an accessibility service) on. ColorOS can switch it off when the phone restarts, and also
 * later, when it closes Spartan in the background — Android then won't reconnect it by itself. A watchdog notices
 * within about a minute: with the one-time "secure settings" permission (granted from a computer) Spartan switches
 * it straight back on; without it, Spartan tells you and takes you to the switch.
 */
object ScreenAccess {
    private const val PREFS = "screen_access"

    private fun me(c: Context) = ComponentName(c, ScreenControl::class.java)
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, 0)

    fun running() = ScreenControl.instance != null

    fun enabledInSettings(c: Context): Boolean = list(c).any { ComponentName.unflattenFromString(it) == me(c) }

    private fun list(c: Context): List<String> =
        Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty().split(':').filter { it.isNotBlank() }

    fun canSelfRestore(c: Context) =
        ContextCompat.checkSelfPermission(c, "android.permission.WRITE_SECURE_SETTINGS") == PackageManager.PERMISSION_GRANTED

    /** The user's choice: keep screen control on (Spartan brings it back whenever the phone switches it off). */
    fun keepOn(c: Context) = prefs(c).getBoolean("keep_on", true)
    fun setKeepOn(c: Context, on: Boolean) = prefs(c).edit().putBoolean("keep_on", on).apply()

    /** Screen control connected: remember that the user wants it. */
    fun connected(c: Context) { prefs(c).edit().putLong("on_at", System.currentTimeMillis()).putLong("down_since", 0).apply() }

    private fun wanted(c: Context) = keepOn(c) && System.currentTimeMillis() - prefs(c).getLong("on_at", 0) < 30L * 86_400_000L

    /** Switches screen control back on by itself (only with the secure-settings permission). */
    fun restore(c: Context): Boolean {
        if (enabledInSettings(c)) return true
        if (!wanted(c) || !canSelfRestore(c)) return false
        return write(c, list(c) + me(c).flattenToString())
    }

    private fun write(c: Context, items: List<String>, enable: Boolean = true): Boolean = runCatching {
        val cr = c.contentResolver
        Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, items.distinct().joinToString(":"))
        if (enable) Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
        prefs(c).edit().putLong("restored_at", System.currentTimeMillis()).apply()
        true
    }.getOrDefault(false)

    fun lastRestored(c: Context) = prefs(c).getLong("restored_at", 0)

    /** How often the phone switched screen control off lately, and when last. */
    fun losses(c: Context): Pair<Int, Long> {
        val week = System.currentTimeMillis() - 7L * 86_400_000L
        val times = prefs(c).getString("lost", "").orEmpty().split(',').mapNotNull { it.toLongOrNull() }.filter { it > week }
        return times.size to (times.maxOrNull() ?: 0L)
    }

    private fun recordLoss(c: Context) {
        val now = System.currentTimeMillis()
        val keep = prefs(c).getString("lost", "").orEmpty().split(',').mapNotNull { it.toLongOrNull() }.filter { now - it < 7L * 86_400_000L }
        prefs(c).edit().putString("lost", (keep + now).takeLast(50).joinToString(",")).apply()
    }

    /** When this run of Spartan first saw screen control missing (kept in memory only, so an old time is never reused). */
    @Volatile private var downSince = 0L

    /**
     * Watchdog, run about once a minute by Spartan's always-on service. It acts only when Android has actually removed
     * screen control from Settings, and then only adds it back. It never switches screen control off: when it is
     * still on in Settings but not yet connected, Android reconnects it by itself.
     */
    suspend fun watch(c: Context) {
        val p = prefs(c)
        if (running() || !wanted(c) || enabledInSettings(c)) { downSince = 0; return }
        val now = System.currentTimeMillis()
        if (downSince == 0L) { downSince = now; return }
        if (now - downSince < 20_000) return
        if (p.getLong("lost_logged", 0) < downSince) { recordLoss(c); p.edit().putLong("lost_logged", now).apply() }
        if (canSelfRestore(c)) { restore(c); return }
        if (now - p.getLong("told_at", 0) < 4 * 3_600_000L) return
        p.edit().putLong("told_at", now).apply()
        Presence.notify(
            c, "Screen control was switched off",
            "Android switched off Spartan's screen control (it does this when Spartan is force-closed, for example by " +
                "clearing it from Recent apps). Tap, then switch on Spartan OS — screen control. See Systems → After a restart.",
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        )
    }

    /** A while after a restart: the watchdog's first look. */
    suspend fun checkAfterRestart(c: Context) {
        restore(c)
        watch(c)
    }
}

/** Why Android closed Spartan lately, from the phone's own record (Android 11+). */
object ExitWatch {
    data class Exit(val at: Long, val reason: String, val forced: Boolean)

    fun recent(c: Context, max: Int = 8): List<Exit> = runCatching {
        val am = c.getSystemService(android.app.ActivityManager::class.java)
        am.getHistoricalProcessExitReasons(c.packageName, 0, max).map { e ->
            val forced = e.reason == android.app.ApplicationExitInfo.REASON_USER_REQUESTED ||
                e.reason == android.app.ApplicationExitInfo.REASON_USER_STOPPED
            Exit(e.timestamp, label(e.reason, e.description), forced)
        }
    }.getOrDefault(emptyList())

    private fun label(r: Int, d: String?): String {
        val base = when (r) {
            android.app.ApplicationExitInfo.REASON_USER_REQUESTED -> "Force-closed (Recent apps clear, Force stop or the phone's clean-up). This switches screen control off."
            android.app.ApplicationExitInfo.REASON_USER_STOPPED -> "Stopped by the user"
            android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> "Closed to free memory"
            android.app.ApplicationExitInfo.REASON_SIGNALED -> "Killed by the system"
            android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "Closed for using too much battery or CPU"
            android.app.ApplicationExitInfo.REASON_CRASH, android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "Crashed"
            android.app.ApplicationExitInfo.REASON_ANR -> "Stopped responding"
            android.app.ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "A permission was changed"
            android.app.ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "Something it relies on closed"
            android.app.ApplicationExitInfo.REASON_EXIT_SELF -> "Closed itself"
            14 -> "Frozen in the background"
            16 -> "Updated"
            else -> "Closed by the system"
        }
        return if (d.isNullOrBlank()) base else "$base ($d)"
    }
}
