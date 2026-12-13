package com.masterchief.v2.sound

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.net.Uri

/** Notification channels that ring with Spartan OS theme tones instead of the phone's default sound. */
object Tones {

    private val OLD = listOf("spartan_reminders", "spartan_nudges", "spartan_nudges-urgent", "spartan_briefing", "spartan_cleanup", "spartan_suggest", "spartan_approvals")

    /** Creates (once) a channel whose sound is [sfx]; returns the channel id to post with. */
    fun channel(context: Context, id: String, name: String, importance: Int, sfx: Sfx): String {
        val nm = context.getSystemService(NotificationManager::class.java)
        val cid = "${id}_t1"
        if (nm.getNotificationChannel(cid) == null) {
            OLD.forEach { runCatching { nm.deleteNotificationChannel(it) } }
            val uri = Uri.parse("android.resource://${context.packageName}/${sfx.res}")
            nm.createNotificationChannel(NotificationChannel(cid, name, importance).apply {
                setSound(uri, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            })
        }
        return cid
    }
}
