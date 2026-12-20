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

    /**
     * Screen control is switched on in Settings but not connected (Spartan was closed in the background and Android
     * won't reconnect it): switch it off and on again, which makes Android connect it afresh.
     */
    suspend fun heal(c: Context): Boolean {
        if (!canSelfRestore(c)) return false
        val mine = me(c)
        val others = list(c).filter { ComponentName.unflattenFromString(it) != mine }
        if (!write(c, others, enable = others.isNotEmpty())) return false
        delay(1200)
        return write(c, others + mine.flattenToString())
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

    /**
     * Watchdog, run about once a minute by Spartan's always-on service: if screen control should be on but isn't,
     * bring it back (or say so, at most every few hours).
     */
    suspend fun watch(c: Context) {
        val p = prefs(c)
        if (running() || !wanted(c)) { if (p.getLong("down_since", 0) != 0L) p.edit().putLong("down_since", 0).apply(); return }
        val now = System.currentTimeMillis()
        val since = p.getLong("down_since", 0)
        if (since == 0L) { p.edit().putLong("down_since", now).apply(); return }   // give Android a minute to reconnect it
        if (now - since < 50_000) return
        if (p.getLong("lost_logged", 0) < since) { recordLoss(c); p.edit().putLong("lost_logged", now).apply() }
        if (canSelfRestore(c)) {
            if (now - lastRestored(c) > 90_000) { if (enabledInSettings(c)) heal(c) else restore(c) }
            return
        }
        if (now - p.getLong("told_at", 0) < 4 * 3_600_000L) return
        p.edit().putLong("told_at", now).apply()
        Presence.notify(
            c, "Screen control was switched off",
            "The phone switched off Spartan's screen control (it does this when it closes apps in the background). " +
                "Tap, then switch on Spartan OS — screen control. To make Spartan bring it back by itself, see Systems → Permissions & startup → After a restart.",
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        )
    }

    /** A while after a restart: the watchdog's first look. */
    suspend fun checkAfterRestart(c: Context) {
        restore(c)
        watch(c)
    }
}
