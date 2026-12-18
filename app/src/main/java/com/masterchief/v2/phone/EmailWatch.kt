package com.masterchief.v2.phone

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.masterchief.v2.MainActivity
import com.masterchief.v2.R
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.ai.ChatMessage
import com.masterchief.v2.ai.Role
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.Collections

/**
 * Watches email notifications (Gmail, Outlook, Yahoo, the OPPO email app…) and asks the
 * quick AI model whether each new email matters. Important ones get a Cortana alert.
 */
object EmailWatch {

    private val EMAIL_APPS = setOf(
        "com.google.android.gm", "com.microsoft.office.outlook", "com.yahoo.mobile.client.android.mail",
        "com.android.email", "com.oneplus.email", "com.coloros.email", "com.samsung.android.email.provider",
        "ch.protonmail.android", "com.readdle.spark", "me.bluemail.mail", "com.fsck.k9", "net.thunderbird.android",
        "com.google.android.apps.inbox", "com.edison.mail",
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val seen = Collections.synchronizedSet(LinkedHashSet<String>())
    private const val CHANNEL = "spartan_important_email"

    fun isEmailApp(pkg: String) = pkg in EMAIL_APPS || pkg.contains("mail", true)

    fun onNotification(context: Context, item: NotificationItem) {
        if (!isEmailApp(item.pkg)) return
        val sig = item.pkg + "|" + item.title + "|" + item.text.take(80)
        if (!seen.add(sig)) return
        if (seen.size > 400) synchronized(seen) { seen.iterator().let { it.next(); it.remove() } }
        val app = context.applicationContext
        scope.launch {
            val settings = SpartanApp.instance.settings.current()
            if (!settings.importantEmailAlerts) return@launch
            val verdict = runCatching {
                SpartanApp.instance.router.chat(
                    Role.QUICK,
                    """
                    You triage the user's email notifications. Decide if this email needs the user's attention soon.
                    IMPORTANT examples: a real person writing to them personally, work or school, deadlines, bills due,
                    payments/bank/security alerts, deliveries needing action, appointments, legal or government mail, replies they're waiting for.
                    NOT important: newsletters, promotions, marketing, social-media digests, automatic receipts with nothing to do.
                    Answer with exactly one line: either
                    IMPORTANT: <why, max 12 words>
                    or
                    SKIP
                    """.trimIndent(),
                    listOf(ChatMessage(true, "App: ${item.app}\nFrom/title: ${item.title}\nPreview: ${item.text}")),
                ).text.trim()
            }.getOrNull() ?: return@launch
            if (verdict.startsWith("IMPORTANT", ignoreCase = true)) {
                alert(app, item, verdict.substringAfter(':', "").trim().ifBlank { "Needs your attention" })
            }
        }
    }

    private fun alert(context: Context, item: NotificationItem, why: String) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Important email alerts", NotificationManager.IMPORTANCE_HIGH))
        val open = context.packageManager.getLaunchIntentForPackage(item.pkg)
            ?: Intent(context, MainActivity::class.java)
        val pi = PendingIntent.getActivity(
            context, item.key.hashCode(), open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        nm.notify(
            9000 + (item.key.hashCode() and 0xFFF),
            NotificationCompat.Builder(context, CHANNEL)
                .setSilent(com.masterchief.v2.auto.Discretion.alert(context, "email", com.masterchief.v2.auto.Discretion.Level.IMPORTANT, "Important email from ${item.title}", why))
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle("Cortana · Important email")
                .setContentText("${item.title}: $why")
                .setStyle(NotificationCompat.BigTextStyle().bigText("${item.title}\n$why\n\n${item.text.take(300)}"))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
        )
    }
}
