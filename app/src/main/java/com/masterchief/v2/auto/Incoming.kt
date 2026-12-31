package com.masterchief.v2.auto

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.masterchief.v2.phone.EmailWatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Buzzes for what other apps bring in: messages, bank alerts and missed calls each feel different ([Buzzes]). It only looks at what the
 * notification manager knows; it doesn't rank or clear anything. Nothing buzzes in Do Not Disturb or the quiet hours.
 */
internal object Incoming {
    private fun p(c: Context) = c.getSharedPreferences("buzzes", 0)
    fun on(c: Context) = p(c).getBoolean("on", true)
    fun setOn(c: Context, v: Boolean) = p(c).edit().putBoolean("on", v).apply()
    fun beat(c: Context, k: Buzzes.Kind): Buzzes.Beat = Buzzes.parse(p(c).getString("beat_" + k.name, null)) ?: k.usual
    fun setBeat(c: Context, k: Buzzes.Kind, b: Buzzes.Beat) = p(c).edit().putString("beat_" + k.name, b.name).apply()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val turn = Mutex()
    @Volatile private var waiting = 0
    private val flow = Buzzes.Flow()

    fun onPosted(service: NotificationListenerService, sbn: StatusBarNotification) {
        val c = service.applicationContext
        if (!on(c)) return
        val n = sbn.notification
        val e = n.extras
        val title = e.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (e.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: e.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
        val looks = NotifManager.looks(c, sbn.packageName, title, title + " " + text, n.category)
        val kind = Buzzes.kind(Buzzes.Note(
            title, text,
            reply = !sbn.isOngoing && (n.category == Notification.CATEGORY_MESSAGE || n.actions.orEmpty().any { it.remoteInputs?.isNotEmpty() == true }),
            sms = SMS.containsMatchIn(sbn.packageName), email = EmailWatch.isEmailApp(sbn.packageName),
            promo = looks.promo, money = looks.money, missedCall = n.category == Notification.CATEGORY_MISSED_CALL, blocked = looks.blocked,
        )) ?: return
        val r = NotificationListenerService.Ranking()
        if (service.currentRanking?.getRanking(sbn.key, r) == true) {
            if (r.importance < NotificationManager.IMPORTANCE_DEFAULT && kind != Buzzes.Kind.MISSED) return      // a muted chat, or an app set to silent
            r.channel?.let { ch -> remember(c, sbn.packageName, ch.id, ch.shouldVibrate()) }
        }
        val vip = kind == Buzzes.Kind.MESSAGE && looks.vip
        val group = !vip && (e.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION) || e.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE) != null)
        if (!flow.ok(sbn.key, "$title|$text|${n.`when`}", group, System.currentTimeMillis())) return
        if (AutoPrefs.driving(c) || Proactive.quietNow(c) || busy(c)) return
        if (waiting >= 3) return
        waiting++
        scope.launch {
            try { turn.withLock { delay(Pocket.buzz(c, kind, twice = vip) + 700) } } finally { waiting-- }
        }
    }

    private val SMS = Regex("\\bmms\\b|\\bsms\\b|messaging")
    /** Do Not Disturb, or a call: the phone may be at the user's ear. */
    private fun busy(c: Context) = c.getSystemService(NotificationManager::class.java).currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL ||
        c.getSystemService(AudioManager::class.java).mode == AudioManager.MODE_IN_CALL

    // ---------------------------------------------------------------- apps that vibrate by themselves as well

    private fun remember(c: Context, pkg: String, channel: String, vibrates: Boolean) {
        val was = p(c).getStringSet("own", emptySet())!!
        val now = was.filterNot { it.substringBefore('|') == pkg }.toSet() + (if (vibrates) setOf("$pkg|$channel") else emptySet())
        if (now != was) p(c).edit().putStringSet("own", now).apply()
    }

    /** The apps whose own vibration the user would feel too: name, and the settings page where it's switched off. */
    fun alsoVibrate(c: Context): List<Pair<String, Intent>> = p(c).getStringSet("own", emptySet())!!.map { v ->
        val pkg = v.substringBefore('|')
        NotifManager.appLabel(c, pkg) to Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
            .putExtra(Settings.EXTRA_CHANNEL_ID, v.substringAfter('|')).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }.sortedBy { it.first }
}
