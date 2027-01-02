package com.masterchief.v2.phone

import android.app.Notification
import android.content.pm.PackageManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Receives every notification so Cortana can summarise them and spot important ones. */
class SpartanNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        com.masterchief.v2.auto.NotificationTidy.listener = this
        runCatching { com.masterchief.v2.auto.Presence.ensure(this, "notification access") }
        NotificationStore.load(this)
        runCatching { activeNotifications?.forEach { capture(it, fresh = false) } }
        runCatching { watchMusic() }
        runCatching { com.masterchief.v2.auto.NotifManager.start(this) }
    }

    override fun onListenerDisconnected() {
        com.masterchief.v2.auto.NotificationTidy.listener = null
        runCatching { com.masterchief.v2.auto.NotifManager.stop(applicationContext) }
        runCatching { sessions?.removeOnActiveSessionsChangedListener(sessionsListener) }
        controllers.forEach { (c, cb) -> runCatching { c.unregisterCallback(cb) } }
        controllers.clear()
        super.onListenerDisconnected()
    }

    // ---------------- music: log what plays, to learn the user's taste ----------------

    private var sessions: android.media.session.MediaSessionManager? = null
    private val controllers = mutableMapOf<android.media.session.MediaController, android.media.session.MediaController.Callback>()
    private val sessionsListener = android.media.session.MediaSessionManager.OnActiveSessionsChangedListener { list -> track(list.orEmpty()) }

    private fun watchMusic() {
        val m = getSystemService(android.media.session.MediaSessionManager::class.java)
        sessions = m
        val me = android.content.ComponentName(this, SpartanNotificationListener::class.java)
        m.addOnActiveSessionsChangedListener(sessionsListener, me)
        track(m.getActiveSessions(me))
    }

    private fun track(list: List<android.media.session.MediaController>) {
        controllers.keys.filter { c -> list.none { it.sessionToken == c.sessionToken } }.forEach { c ->
            controllers.remove(c)?.let { runCatching { c.unregisterCallback(it) } }
        }
        list.filter { c -> controllers.keys.none { it.sessionToken == c.sessionToken } }.forEach { c ->
            val cb = object : android.media.session.MediaController.Callback() {
                override fun onMetadataChanged(metadata: android.media.MediaMetadata?) = logIfPlaying(c)
                override fun onPlaybackStateChanged(state: android.media.session.PlaybackState?) = logIfPlaying(c)
            }
            c.registerCallback(cb)
            controllers[c] = cb
            logIfPlaying(c)
        }
    }

    private fun logIfPlaying(c: android.media.session.MediaController) {
        if (c.playbackState?.state != android.media.session.PlaybackState.STATE_PLAYING) return
        val md = c.metadata ?: return
        val title = md.getString(android.media.MediaMetadata.METADATA_KEY_TITLE).orEmpty()
        val artist = (md.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST) ?: md.getString(android.media.MediaMetadata.METADATA_KEY_ALBUM_ARTIST)).orEmpty()
        val album = md.getString(android.media.MediaMetadata.METADATA_KEY_ALBUM).orEmpty()
        // skip videos/podcasts without an artist from video apps, and very short clips
        val dur = md.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION)
        if (artist.isBlank() || (dur in 1..45_000)) return
        com.masterchief.v2.memory.MemoryStore.logPlay(this, appLabel(c.packageName), title, artist, album)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) = capture(sbn, fresh = true)

    override fun onNotificationRemoved(sbn: StatusBarNotification, rankingMap: NotificationListenerService.RankingMap?, reason: Int) {
        runCatching { com.masterchief.v2.auto.NotifManager.onRemoved(applicationContext, sbn, reason) }
        onNotificationRemoved(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.notification.category == Notification.CATEGORY_CALL) runCatching { com.masterchief.v2.extras.CallAnnouncer.ended(sbn.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty(), sbn.notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()) }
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
        if (fresh) runCatching { com.masterchief.v2.drive.Parking.ticket(this, item.pkg, item.app, "${item.title}\n${item.text}", item.time) }
        if (fresh) runCatching { com.masterchief.v2.auto.NotificationTidy.onPosted(this, sbn, item) }
    }

    private fun appLabel(pkg: String): String = runCatching {
        val pm = packageManager
        pm.getApplicationLabel(
            if (android.os.Build.VERSION.SDK_INT >= 33) pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
            else @Suppress("DEPRECATION") pm.getApplicationInfo(pkg, 0)
        ).toString()
    }.getOrDefault(pkg.substringAfterLast('.'))
}
