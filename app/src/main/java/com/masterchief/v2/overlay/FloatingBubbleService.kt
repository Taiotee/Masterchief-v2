package com.masterchief.v2.overlay

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.masterchief.v2.MainActivity
import com.masterchief.v2.R
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.sound.Sfx
import kotlin.math.abs

/** Keeps the floating Cortana and Master Chief icons on screen over every app. */
class FloatingBubbleService : Service() {

    private lateinit var wm: WindowManager
    private val bubbles = mutableListOf<View>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        startInForeground()
        if (Settings.canDrawOverlays(this)) {
            addBubble(chief = false, startY = 420)
            addBubble(chief = true, startY = 620)
        } else {
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        bubbles.forEach { runCatching { wm.removeView(it) } }
        bubbles.clear()
        super.onDestroy()
    }

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Spartan OS presence", NotificationManager.IMPORTANCE_MIN).apply {
                description = "Keeps Cortana and Master Chief available over other apps"
                setShowBadge(false)
            }
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Spartan OS online")
            .setContentText("Cortana and Master Chief are standing by")
            .setOngoing(true)
            .setContentIntent(open)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun addBubble(chief: Boolean, startY: Int) {
        val sizePx = (resources.displayMetrics.density * 72).toInt()
        val view = BubbleView(this, chief)
        val params = WindowManager.LayoutParams(
            sizePx, sizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = resources.displayMetrics.widthPixels - sizePx
            y = startY
        }

        var downX = 0f
        var downY = 0f
        var startX = 0
        var startYPos = 0
        var moved = false
        view.setOnTouchListener { v, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = params.x; startYPos = params.y; moved = false
                    (v as BubbleView).active = true
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (abs(dx) > 12 || abs(dy) > 12) moved = true
                    params.x = startX + dx.toInt()
                    params.y = startYPos + dy.toInt()
                    wm.updateViewLayout(v, params)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    (v as BubbleView).active = false
                    if (moved) {
                        // snap to the nearest screen edge
                        val w = resources.displayMetrics.widthPixels
                        params.x = if (params.x + sizePx / 2 < w / 2) 0 else w - sizePx
                        wm.updateViewLayout(v, params)
                    } else if (e.action == MotionEvent.ACTION_UP) {
                        onBubbleTapped(chief)
                    }
                    true
                }
                else -> false
            }
        }
        wm.addView(view, params)
        bubbles += view
    }

    private fun onBubbleTapped(chief: Boolean) {
        val app = SpartanApp.instance
        app.sounds.play(if (chief) Sfx.CHIEF else Sfx.WAKE)
        app.sounds.haptic()
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_OPEN, if (chief) MainActivity.OPEN_CHIEF else MainActivity.OPEN_CORTANA)
        )
    }

    companion object {
        private const val CHANNEL = "spartan_presence"
        private const val NOTIFICATION_ID = 117

        fun start(context: Context) {
            context.startForegroundService(Intent(context, FloatingBubbleService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, FloatingBubbleService::class.java))
        }
    }
}
