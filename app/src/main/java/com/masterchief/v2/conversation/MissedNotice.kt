package com.masterchief.v2.conversation

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.masterchief.v2.MainActivity
import com.masterchief.v2.R
import com.masterchief.v2.auto.AutoReceiver

/** Is the phone connected, and the one notification that asks about orders that weren't done. */
internal object MissedNotice {
    private const val ID = 7990
    private var waiting: ConnectivityManager.NetworkCallback? = null

    fun online(c: Context): Boolean = runCatching {
        val cm = c.getSystemService(ConnectivityManager::class.java)
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }.getOrDefault(true)

    /** Runs [then] once, when the internet really works again. */
    @Synchronized
    fun whenOnline(c: Context, then: () -> Unit) {
        if (waiting != null) return
        val cm = c.getSystemService(ConnectivityManager::class.java)
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return
                synchronized(this@MissedNotice) {
                    if (waiting !== this) return
                    waiting = null
                }
                runCatching { cm.unregisterNetworkCallback(this) }
                then()
            }
        }
        waiting = cb
        runCatching { cm.registerDefaultNetworkCallback(cb) }.onFailure { waiting = null }
    }

    fun show(c: Context, text: String) {
        if (ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            android.os.Build.VERSION.SDK_INT >= 33) return
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        fun choice(yes: Boolean) = PendingIntent.getBroadcast(
            c, ID + (if (yes) 1 else 2), Intent(c, AutoReceiver::class.java).setAction(AutoReceiver.ACTION_MISSED).putExtra("yes", yes), flags
        )
        val open = PendingIntent.getActivity(c, ID, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), flags)
        val ch = com.masterchief.v2.sound.Tones.channel(c, "spartan_missed", "Orders that weren't done", NotificationManager.IMPORTANCE_DEFAULT, com.masterchief.v2.sound.Sfx.APPROVE)
        c.getSystemService(NotificationManager::class.java).notify(
            ID, NotificationCompat.Builder(c, ch).setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle("Not done yet").setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(open).setAutoCancel(true)
                .addAction(0, "Do it", choice(true)).addAction(0, "No, leave it", choice(false)).build()
        )
    }

    fun clear(c: Context) = c.getSystemService(NotificationManager::class.java).cancel(ID)
}
