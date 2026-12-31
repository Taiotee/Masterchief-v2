package com.masterchief.v2.auto

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.masterchief.v2.MainActivity
import com.masterchief.v2.R
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.conversation.Persona
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Reminders, the Night / Wake-up routines, reminder suggestions, and re-arming everything after a restart. */
class AutoReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val ctx = context.applicationContext
        val pending = goAsync()
        scope.launch {
            try {
                withTimeoutOrNull(25_000) { handle(ctx, intent) }
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun handle(ctx: Context, intent: Intent) {
        when (intent.action) {
            ACTION_REMINDER -> {
                val r = Reminders.fired(ctx, intent.getLongExtra("id", -1)) ?: return
                val note = (r.id % 100000).toInt() + 30000
                show(ctx, note, if (r.urgent) "⏰ Urgent reminder" else "⏰ Reminder", r.text, "spartan_reminders", "Reminders", NotificationManager.IMPORTANCE_HIGH)
                runCatching { SpartanApp.instance.conversation.note(Persona.CORTANA, (if (r.urgent) "⏰ Urgent reminder: " else "⏰ Reminder: ") + r.text) }
                if (r.urgent) Routines.urgent(ctx, r.id, r.text, 0, note) else if (com.masterchief.v2.voice.Discreet.isTimer(r.text)) Routines.say(r.text, PocketRules.Weight.TIMER, note) else Routines.say("Reminder. ${r.text}")
            }
            ACTION_URGENT -> Routines.urgent(ctx, intent.getLongExtra("id", 0), intent.getStringExtra("text").orEmpty(), intent.getIntExtra("tries", 1), (intent.getLongExtra("id", 0) % 100000).toInt() + 30000)
            ACTION_BUZZ -> Pocket.buzzAgain(ctx, intent.getIntExtra("note", 0), intent.getIntExtra("times", 1),
                Buzzes.Kind.entries.firstOrNull { it.name == intent.getStringExtra("kind") } ?: Buzzes.Kind.URGENT)
            ACTION_ADD_SUGGESTED -> {
                val msg = Reminders.add(ctx, intent.getStringExtra("text").orEmpty(), intent.getLongExtra("at", 0))
                ctx.getSystemService(NotificationManager::class.java).cancel(intent.getIntExtra("notif", 0))
                runCatching { SpartanApp.instance.conversation.note(Persona.CORTANA, "✓ $msg") }
            }
            ACTION_CARE_REPLY -> scope.launch { com.masterchief.v2.memory.Care.replied(ctx, intent.getLongExtra("id", 0), intent) }      // may take longer than a receiver is given
            ACTION_CARE_STOP -> com.masterchief.v2.memory.Care.unwanted(ctx, intent.getLongExtra("id", 0))
            ACTION_NUDGE -> {
                Proactive.feedback(ctx, intent.getStringExtra("key").orEmpty(), intent.getStringExtra("value").orEmpty())
                com.masterchief.v2.memory.FollowUps.answered(ctx, intent.getStringExtra("key").orEmpty())
                ctx.getSystemService(NotificationManager::class.java).cancel(intent.getIntExtra("notif", 0))
            }
            ACTION_NOISY -> {
                NotifManager.noisyChoice(ctx, intent.getStringExtra("pkg").orEmpty(), intent.getStringExtra("choice").orEmpty())
                ctx.getSystemService(NotificationManager::class.java).cancel(intent.getIntExtra("notif", 0))
            }
            ACTION_SKILL -> {
                com.masterchief.v2.skills.SkillJob.enqueue(ctx, intent.getLongExtra("id", 0), intent.getLongExtra("slot", 0))
                com.masterchief.v2.skills.Skills.schedule(ctx)      // set the next one
            }
            ACTION_SKILL_NOW -> {
                val id = intent.getLongExtra("id", 0)
                ctx.getSystemService(NotificationManager::class.java).cancel(com.masterchief.v2.skills.SkillJob.noteId(id))
                com.masterchief.v2.skills.SkillJob.enqueue(ctx, id, System.currentTimeMillis())
            }
            ACTION_MISSED -> SpartanApp.instance.conversation.missedChoice(intent.getBooleanExtra("yes", false))
            ACTION_NIGHT -> {
                val r = Routines.run(ctx, "night")
                show(ctx, 7960, "🌙 Night mode", r, "spartan_routines", "Routines", NotificationManager.IMPORTANCE_LOW)
                Routines.schedule(ctx)
            }
            ACTION_WAKE -> {
                if (AutoPrefs.nightOn(ctx)) Routines.run(ctx, "wake")
                else if (AutoPrefs.briefingOn(ctx)) BriefingWorker.runNow(ctx)
                Routines.schedule(ctx)
            }
            ACTION_RESCHEDULE -> {
                Reminders.rescheduleAll(ctx)
                Routines.schedule(ctx)
            }
        }
    }

    private fun show(ctx: Context, id: Int, title: String, text: String, channel: String, channelName: String, importance: Int) {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val cid = com.masterchief.v2.sound.Tones.channel(
            ctx, channel, channelName, importance,
            if (channel == "spartan_reminders") com.masterchief.v2.sound.Sfx.REMINDER else com.masterchief.v2.sound.Sfx.SESSION_END
        )
        val open = PendingIntent.getActivity(
            ctx, id, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        nm.notify(
            id,
            NotificationCompat.Builder(ctx, cid)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle(title).setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(if (importance >= NotificationManager.IMPORTANCE_HIGH) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_LOW)
                .setCategory(if (channel == "spartan_reminders") NotificationCompat.CATEGORY_REMINDER else NotificationCompat.CATEGORY_STATUS)
                .setContentIntent(open).setAutoCancel(true).build()
        )
    }

    companion object {
        const val ACTION_REMINDER = "com.masterchief.v2.REMINDER"
        /** An urgent reminder that came during a call, tried again. */
        const val ACTION_BUZZ = "com.masterchief.v2.BUZZ"
        const val ACTION_URGENT = "com.masterchief.v2.URGENT"
        const val ACTION_ADD_SUGGESTED = "com.masterchief.v2.ADD_REMINDER"
        const val ACTION_SKILL = "com.masterchief.v2.SKILL"
        const val ACTION_SKILL_NOW = "com.masterchief.v2.SKILL_NOW"
        /** The user's answer (from the notification) to "Do you still want them?". */
        const val ACTION_MISSED = "com.masterchief.v2.MISSED"
        const val ACTION_NIGHT = "com.masterchief.v2.NIGHT"
        const val ACTION_CARE_REPLY = "com.masterchief.v2.CARE_REPLY"
        const val ACTION_CARE_STOP = "com.masterchief.v2.CARE_STOP"
        const val ACTION_NUDGE = "com.masterchief.v2.NUDGE"
        const val ACTION_NOISY = "com.masterchief.v2.NOISY"
        const val ACTION_WAKE = "com.masterchief.v2.WAKE"
        const val ACTION_RESCHEDULE = "com.masterchief.v2.RESCHEDULE"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }
}

/** Re-arms reminders and routines after a restart or an app update (the only receiver other apps can reach). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val restart = intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action?.endsWith("QUICKBOOT_POWERON") == true
        if (!restart && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        // Wake word, floating icons and screen control first, so Spartan is responsive straight away.
        if (restart) runCatching { Presence.ensure(context, "restart") } else runCatching { Presence.start(context) }
        runCatching { Reminders.rescheduleAll(context.applicationContext) }
        runCatching { Routines.schedule(context.applicationContext) }
        runCatching { CleanupWorker.schedule(context.applicationContext) }
        runCatching { CleanupWorker.catchUp(context.applicationContext) }
        runCatching { NotificationTidy.ensureListener(context.applicationContext) }
        runCatching { Proactive.schedule(context.applicationContext) }
        runCatching { com.masterchief.v2.drive.Parking.restore(context.applicationContext) }
        runCatching { com.masterchief.v2.finance.FinanceWorker.schedule(context.applicationContext) }
        runCatching { com.masterchief.v2.update.Updater.schedule(context.applicationContext) }
        runCatching { com.masterchief.v2.skills.Skills.schedule(context.applicationContext) }
        if (restart) runCatching { com.masterchief.v2.extras.LostPhone.checkSim(context.applicationContext) }
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) runCatching { com.masterchief.v2.update.Updater.installed(context.applicationContext) }
    }
}
