package com.masterchief.v2.auto

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import com.masterchief.v2.MainActivity
import com.masterchief.v2.R
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.ai.ChatMessage
import com.masterchief.v2.ai.Role
import com.masterchief.v2.conversation.Persona
import com.masterchief.v2.docs.Duplicates
import com.masterchief.v2.email.Mail
import com.masterchief.v2.phone.Capability
import com.masterchief.v2.phone.PhoneData
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The morning briefing: weather, schedule, reminders, what came in overnight, email and storage. */
object Briefing {

    private const val CHANNEL = "spartan_briefing"

    /** Gathers the raw facts for a briefing (each part is skipped if it fails or isn't allowed). */
    suspend fun facts(context: Context): String {
        val sb = StringBuilder()
        sb.append("NOW: ").append(SimpleDateFormat("EEEE d MMMM yyyy, HH:mm", Locale.getDefault()).format(Date())).append("\n\n")
        val city = AutoPrefs.city(context)
        if (city.isNotBlank()) sb.append(part { Weather.today(city) }).append("\n\n")
        if (Capability.CALENDAR.granted(context)) sb.append("CALENDAR (today & tomorrow):\n").append(part { PhoneData.calendar(context, 0, 1) }).append("\n\n")
        val rem = Reminders.all(context).filter { it.at < System.currentTimeMillis() + 36 * 3_600_000L }
        if (rem.isNotEmpty()) sb.append("REMINDERS:\n").append(rem.joinToString("\n") { Reminders.describe(it) }).append("\n\n")
        if (Capability.NOTIFICATIONS.granted(context)) {
            sb.append("NOTIFICATIONS (last 10 hours):\n").append(part { PhoneData.notifications(context, 30, null, 10) }).append("\n\n")
        }
        val digest = NotificationTidy.digest(context, 10)
        if (digest.isNotBlank()) sb.append("QUIETED NOTIFICATIONS:\n").append(digest).append("\n\n")
        val accounts = SpartanApp.instance.settings.current().mailAccounts
        accounts.forEachIndexed { i, acc ->
            sb.append("UNREAD EMAIL (${acc.label}, last day):\n").append(part { Mail.list(acc, 8, null, true, 1, "${i + 1}-") }).append("\n\n")
        }
        Duplicates.refresh(context)
        sb.append("PHONE: storage ${StorageAdvisor.summaryLine()}")
        if (Duplicates.status.value.lastRemoved > 0) sb.append("; last clean-up removed ${Duplicates.status.value.lastRemoved} duplicates (${PhoneData.size(Duplicates.status.value.lastFreed)})")
        if (StorageAdvisor.isLow()) sb.append("; STORAGE IS LOW")
        return sb.toString()
    }

    private suspend fun part(block: suspend () -> String): String =
        withTimeoutOrNull(25_000) { runCatching { block() }.getOrElse { "(unavailable: ${it.message})" } } ?: "(timed out)"

    suspend fun compose(context: Context): String {
        val f = facts(context)
        val text = runCatching {
            SpartanApp.instance.router.chat(
                Role.CORTANA,
                """
                You are Cortana giving the user their morning briefing on their phone. Using ONLY the facts given,
                write a warm, crisp briefing of at most 150 words: greeting, weather (what to wear / umbrella),
                today's schedule, reminders, anything important that came in (people, bills, banks, deliveries —
                skip promotions), important unread email, then a one-line phone status if relevant. Plain text,
                short lines, no markdown symbols. If a section has nothing, leave it out.
                """.trimIndent(),
                listOf(ChatMessage(true, f)),
            ).text.trim()
        }.getOrNull()
        return text?.takeIf { it.isNotBlank() } ?: ("Morning briefing (AI unavailable — raw facts):\n" + f.take(1500))
    }

    /** Composes and delivers: notification, a note in Cortana's chat, optional voice and email to self. */
    suspend fun deliver(context: Context): String {
        val text = compose(context)
        AutoPrefs.setLastBriefing(context, text)
        if (java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY) < 8) runCatching { com.masterchief.v2.extras.Medals.add(context, "early_riser") }
        notify(context, text)
        runCatching { SpartanApp.instance.conversation.note(Persona.CORTANA, "☀ MORNING BRIEFING\n$text") }
        if (AutoPrefs.briefingSpeak(context)) Routines.say(text)
        if (AutoPrefs.briefingEmail(context)) {
            SpartanApp.instance.settings.current().mailAccounts.firstOrNull()?.let { acc ->
                runCatching {
                    Mail.send(acc, acc.address, "Morning briefing — " + SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(Date()), text, null)
                }
            }
        }
        return text
    }

    private fun notify(context: Context, text: String) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = context.getSystemService(NotificationManager::class.java)
        val ch = com.masterchief.v2.sound.Tones.channel(context, CHANNEL, "Morning briefing", NotificationManager.IMPORTANCE_DEFAULT, com.masterchief.v2.sound.Sfx.BRIEFING)
        val open = PendingIntent.getActivity(
            context, 7950, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        nm.notify(
            7950,
            NotificationCompat.Builder(context, ch)
                .setSilent(com.masterchief.v2.auto.Discretion.alert(context, "briefing", com.masterchief.v2.auto.Discretion.Level.NORMAL, "Morning briefing", "", sfx = com.masterchief.v2.sound.Sfx.BRIEFING, say = "Your morning briefing is ready."))
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle("☀ Morning briefing")
                .setContentText(text.lineSequence().firstOrNull { it.isNotBlank() } ?: text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(open).setAutoCancel(true).build()
        )
    }
}

/** Runs the briefing in the background (so it survives the alarm's short time limit). */
class BriefingWorker(context: Context, params: androidx.work.WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        runCatching { Briefing.deliver(applicationContext) }
        return Result.success()
    }

    companion object {
        fun runNow(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                "briefing", ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<BriefingWorker>().setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST).build()
            )
        }
    }
}
