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
import com.masterchief.v2.data.PortraitStore
import com.masterchief.v2.sound.Sfx
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.abs

/** Keeps the floating Cortana and Master Chief icons on screen over every app. */
class FloatingBubbleService : Service() {

    private lateinit var wm: WindowManager
    private val bubbles = mutableListOf<View>()
    private var closeTarget: CloseTargetView? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        startInForeground()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        // (Re)build the icons now and whenever a portrait changes.
        scope.launch {
            PortraitStore.version.collect { showBubbles() }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_HIDE) hideAll()
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        removeBubbles()
        closeTarget?.let { runCatching { wm.removeView(it) } }
        closeTarget = null
        super.onDestroy()
    }

    private fun showBubbles() {
        val positions = bubbles.map { (it.layoutParams as WindowManager.LayoutParams).let { p -> p.x to p.y } }
        removeBubbles()
        addBubble(chief = false, start = positions.getOrNull(0))
        addBubble(chief = true, start = positions.getOrNull(1))
    }

    private fun removeBubbles() {
        bubbles.forEach { runCatching { wm.removeView(it) } }
        bubbles.clear()
    }

    /** Turns the floating icons off (drag-to-close or the notification's Hide button). */
    private fun hideAll() {
        SpartanApp.instance.sounds.play(Sfx.TICK)
        scope.launch {
            SpartanApp.instance.settings.setOverlay(false)
            stopSelf()
        }
    }

    private fun showCloseTarget(show: Boolean) {
        val size = (resources.displayMetrics.density * 76).toInt()
        if (show && closeTarget == null) {
            val v = CloseTargetView(this)
            val p = WindowManager.LayoutParams(
                size, size,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = (resources.displayMetrics.density * 72).toInt()
            }
            wm.addView(v, p)
            closeTarget = v
        } else if (!show) {
            closeTarget?.let { runCatching { wm.removeView(it) } }
            closeTarget = null
        }
    }

    /** True when the dragged icon's centre is over the close target. */
    private fun overCloseTarget(rawX: Float, rawY: Float): Boolean {
        val dm = resources.displayMetrics
        val cx = dm.widthPixels / 2f
        val cy = dm.heightPixels - dm.density * (72 + 38)
        val dx = rawX - cx
        val dy = rawY - cy
        return dx * dx + dy * dy < (dm.density * 70) * (dm.density * 70)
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
            .addAction(
                0, "Hide icons",
                PendingIntent.getService(
                    this, 1,
                    Intent(this, FloatingBubbleService::class.java).setAction(ACTION_HIDE),
                    PendingIntent.FLAG_IMMUTABLE
                )
            )
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun addBubble(chief: Boolean, start: Pair<Int, Int>?) {
        val sizePx = (resources.displayMetrics.density * 72).toInt()
        val view = BubbleView(this, chief)
        val params = WindowManager.LayoutParams(
            sizePx, sizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = start?.first ?: (resources.displayMetrics.widthPixels - sizePx)
            y = start?.second ?: (if (chief) 620 else 420)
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
                    if (!moved && (abs(dx) > 12 || abs(dy) > 12)) {
                        moved = true
                        showCloseTarget(true)
                    }
                    params.x = startX + dx.toInt()
                    params.y = startYPos + dy.toInt()
                    wm.updateViewLayout(v, params)
                    closeTarget?.hot = overCloseTarget(e.rawX, e.rawY)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    (v as BubbleView).active = false
                    val drop = moved && overCloseTarget(e.rawX, e.rawY)
                    showCloseTarget(false)
                    if (drop) {
                        hideAll()
                    } else if (moved) {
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
        const val ACTION_HIDE = "com.masterchief.v2.HIDE_ICONS"

        fun start(context: Context) {
            context.startForegroundService(Intent(context, FloatingBubbleService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, FloatingBubbleService::class.java))
        }
    }
}
