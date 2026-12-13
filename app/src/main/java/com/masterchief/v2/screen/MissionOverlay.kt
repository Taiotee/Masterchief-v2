package com.masterchief.v2.screen

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import com.masterchief.v2.R

/**
 * The small HUD panel shown while Master Chief operates another app: what he's doing,
 * a STOP button, and — for anything risky — Approve / Cancel. Drawn as an accessibility
 * overlay so it works on top of any app.
 */
class MissionOverlay(private val context: Context) {

    private val wm = context.getSystemService(WindowManager::class.java)
    private var root: LinearLayout? = null
    private var status: TextView? = null
    private var detail: TextView? = null
    private var buttons: LinearLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private val dp = context.resources.displayMetrics.density

    private val gold = Color.parseColor("#E8B04A")
    private val green = Color.parseColor("#7FA650")
    private val white = Color.parseColor("#D9F4FF")
    private val dim = Color.parseColor("#7FA3B5")

    private fun font(id: Int) = runCatching { ResourcesCompat.getFont(context, id) }.getOrNull() ?: Typeface.MONOSPACE

    private fun ensure() {
        if (root != null) return
        val bg = GradientDrawable().apply {
            setColor(Color.parseColor("#E607131C")); cornerRadius = 10 * dp; setStroke((1.5f * dp).toInt(), green)
        }
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = bg
            setPadding((12 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt(), (8 * dp).toInt())
        }
        status = TextView(context).apply {
            setTextColor(green); textSize = 12f; typeface = font(R.font.sharetech_mono); letterSpacing = 0.08f
        }
        detail = TextView(context).apply {
            setTextColor(white); textSize = 14f; typeface = font(R.font.rajdhani_semibold); maxLines = 6
        }
        buttons = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        box.addView(status); box.addView(detail); box.addView(buttons)
        val p = WindowManager.LayoutParams(
            (context.resources.displayMetrics.widthPixels - 24 * dp).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = (34 * dp).toInt() }
        runCatching { wm.addView(box, p) }.onFailure { return }
        root = box; params = p
    }

    private fun button(label: String, color: Int, filled: Boolean, onClick: () -> Unit) = TextView(context).apply {
        text = label
        setTextColor(if (filled) Color.BLACK else color)
        textSize = 13f; typeface = font(R.font.orbitron_bold)
        setPadding((14 * dp).toInt(), (8 * dp).toInt(), (14 * dp).toInt(), (8 * dp).toInt())
        background = GradientDrawable().apply {
            cornerRadius = 6 * dp; setStroke((1.5f * dp).toInt(), color); if (filled) setColor(color) else setColor(Color.TRANSPARENT)
        }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginStart = (8 * dp).toInt(); topMargin = (8 * dp).toInt()
        }
        setOnClickListener { onClick() }
    }

    /** Progress line with a STOP button. */
    fun showStep(step: String, onStop: () -> Unit) = post {
        ensure()
        status?.text = "◆ MASTER CHIEF · MISSION ACTIVE"
        status?.setTextColor(green)
        detail?.text = step
        buttons?.removeAllViews()
        buttons?.addView(button("■ STOP", Color.parseColor("#FF4D5E"), false, onStop))
    }

    /** Asks before a risky step. */
    fun showApproval(title: String, body: String, onApprove: () -> Unit, onCancel: () -> Unit) = post {
        ensure()
        status?.text = "▲ APPROVAL NEEDED"
        status?.setTextColor(gold)
        detail?.text = if (body.isBlank()) title else "$title\n“${body.take(300)}”"
        buttons?.removeAllViews()
        buttons?.addView(button("CANCEL", dim, false, onCancel))
        buttons?.addView(button("◉ APPROVE", gold, true, onApprove))
    }

    fun showResult(textLine: String, onOpen: () -> Unit) = post {
        ensure()
        status?.text = "◆ MISSION COMPLETE · TAP TO OPEN CHAT"
        status?.setTextColor(green)
        detail?.text = textLine.take(400)
        buttons?.removeAllViews()
        root?.setOnClickListener { onOpen() }
    }

    fun hide() = post {
        root?.let { runCatching { wm.removeView(it) } }
        root = null; status = null; detail = null; buttons = null
    }

    fun setVisible(v: Boolean) = post { root?.visibility = if (v) View.VISIBLE else View.INVISIBLE }

    /** While a gesture is dispatched, the panel must let the touch through. */
    fun passThrough(on: Boolean) = post {
        val r = root ?: return@post
        val p = params ?: return@post
        p.flags = if (on) p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        runCatching { wm.updateViewLayout(r, p) }
    }

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private fun post(block: () -> Unit) {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) block() else main.post(block)
    }
}
