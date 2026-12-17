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
                .setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(pi).setAutoCancel(true).build()
        )
    }
}

/**
 * Screen control (an accessibility service) after restarts. ColorOS can switch it off when the phone restarts.
 * With the one-time "secure settings" permission (granted from a computer) Spartan switches it straight back on;
 * without it, Spartan tells you and takes you to the switch.
 */
object ScreenAccess {
    private const val PREFS = "screen_access"

    private fun me(c: Context) = ComponentName(c, ScreenControl::class.java)

    fun running() = ScreenControl.instance != null

    fun enabledInSettings(c: Context): Boolean {
        val list = Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        return list.split(':').any { ComponentName.unflattenFromString(it) == me(c) }
    }

    fun canSelfRestore(c: Context) =
        ContextCompat.checkSelfPermission(c, "android.permission.WRITE_SECURE_SETTINGS") == PackageManager.PERMISSION_GRANTED

    /** Screen control connected: remember that the user wants it. */
    fun connected(c: Context) { c.getSharedPreferences(PREFS, 0).edit().putLong("on_at", System.currentTimeMillis()).apply() }

    private fun wanted(c: Context) = System.currentTimeMillis() - c.getSharedPreferences(PREFS, 0).getLong("on_at", 0) < 30L * 86_400_000L

    /** Switches screen control back on by itself when it was on before and the phone switched it off. */
    fun restore(c: Context): Boolean {
        if (enabledInSettings(c)) return true
        if (!wanted(c) || !canSelfRestore(c)) return false
        return runCatching {
            val cr = c.contentResolver
            val list = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            val add = me(c).flattenToString()
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, if (list.isBlank()) add else "$list:$add")
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            c.getSharedPreferences(PREFS, 0).edit().putLong("restored_at", System.currentTimeMillis()).apply()
            true
        }.getOrDefault(false)
    }

    fun lastRestored(c: Context) = c.getSharedPreferences(PREFS, 0).getLong("restored_at", 0)

    /** A while after a restart: if screen control was on before and is still off, say so once. */
    fun checkAfterRestart(c: Context) {
        if (running() || !wanted(c)) return
        if (restore(c)) return
        Presence.notify(
            c, "Screen control is off after the restart",
            "The phone switched off Spartan's screen control when it restarted. Tap to switch it back on " +
                "(Installed apps → Spartan OS — screen control). To stop this happening, see Systems → After a restart.",
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        )
    }
}
