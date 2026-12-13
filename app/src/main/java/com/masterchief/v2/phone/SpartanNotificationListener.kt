package com.masterchief.v2.phone

import android.app.Notification
import android.content.pm.PackageManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Receives every notification so Cortana can summarise them and spot important ones. */
class SpartanNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        NotificationStore.load(this)
        runCatching { activeNotifications?.forEach { capture(it, fresh = false) } }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) = capture(sbn, fresh = true)

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        QuickReply.forget(sbn.key)
        NotificationStore.removed(this, sbn.key)
    }

    private fun capture(sbn: StatusBarNotification, fresh: Boolean) {
        if (sbn.packageName == packageName) return
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        if (sbn.isOngoing && n.category in setOf(Notification.CATEGORY_SERVICE, Notification.CATEGORY_TRANSPORT, Notification.CATEGORY_PROGRESS)) return
        val e = n.extras
        val title = e.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (e.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: e.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return
        val app = appLabel(sbn.packageName)
        val canReply = QuickReply.track(sbn.key, n, app, title)
        val item = NotificationItem(
            key = sbn.key,
            pkg = sbn.packageName,
            app = app,
            title = title.take(200),
            text = text.take(600),
            time = sbn.postTime,
            canReply = canReply,
        )
        NotificationStore.posted(this, item)
        if (fresh) EmailWatch.onNotification(this, item)
    }

    private fun appLabel(pkg: String): String = runCatching {
        val pm = packageManager
        pm.getApplicationLabel(
            if (android.os.Build.VERSION.SDK_INT >= 33) pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
            else @Suppress("DEPRECATION") pm.getApplicationInfo(pkg, 0)
        ).toString()
    }.getOrDefault(pkg.substringAfterLast('.'))
}
