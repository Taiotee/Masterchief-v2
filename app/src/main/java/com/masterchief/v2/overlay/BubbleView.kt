package com.masterchief.v2.overlay

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.animation.LinearInterpolator
import com.masterchief.v2.R
import com.masterchief.v2.data.PortraitOwner
import com.masterchief.v2.data.PortraitStore
import kotlin.math.sin

/**
 * Floating portrait icon: detailed artwork (armoured helmet / holographic Cortana)
 * inside a live animated HUD ring that glows, rotates and flickers.
 */
@SuppressLint("ViewConstructor")
class BubbleView(context: Context, private val chief: Boolean) : View(context) {

    private val accent = if (chief) Color.parseColor("#7FA650") else Color.parseColor("#4FD8FF")
    private val portrait: Bitmap = circular(
        PortraitStore.load(context, if (chief) PortraitOwner.CHIEF else PortraitOwner.CORTANA)
            ?: BitmapFactory.decodeResource(resources, if (chief) R.drawable.portrait_chief else R.drawable.portrait_cortana)
    )
    private val src = Rect(0, 0, portrait.width, portrait.height)
    private val dst = RectF()
    private val arc = RectF()
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.BUTT }
    private var t = 0f

    /** Brightens and speeds up the ring (touch, listening, acting). */
    var active: Boolean = false
        set(value) { field = value; invalidate() }

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 6000
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { t = it.animatedValue as Float; invalidate() }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); animator.start() }
    override fun onDetachedFromWindow() { animator.cancel(); super.onDetachedFromWindow() }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(width, height) / 2f
        val pulse = (sin(t * 4 * Math.PI) * 0.5 + 0.5).toFloat()

        // outer glow
        val ga = ((if (active) 150 else 80) * (0.7f + 0.3f * pulse)).toInt()
        glow.shader = RadialGradient(cx, cy, r, intArrayOf(withAlpha(accent, ga), withAlpha(accent, ga / 3), Color.TRANSPARENT), floatArrayOf(0.6f, 0.82f, 1f), Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, r, glow)

        // portrait (Cortana flickers subtly like a hologram)
        val pr = r * 0.80f
        dst.set(cx - pr, cy - pr, cx + pr, cy + pr)
        bmpPaint.alpha = if (!chief && ((t * 97).toInt() % 23 == 0)) 190 else 255
        canvas.drawBitmap(portrait, src, dst, bmpPaint)

        // rotating segmented HUD ring
        val rot = t * 360f * (if (active) 3f else 1f)
        ring.color = withAlpha(accent, if (active) 255 else 200)
        ring.strokeWidth = r * 0.055f
        arc.set(cx - r * 0.90f, cy - r * 0.90f, cx + r * 0.90f, cy + r * 0.90f)
        for (i in 0 until 3) canvas.drawArc(arc, rot + i * 120f, 70f, false, ring)
        ring.strokeWidth = r * 0.02f
        ring.color = withAlpha(accent, 120)
        arc.set(cx - r * 0.97f, cy - r * 0.97f, cx + r * 0.97f, cy + r * 0.97f)
        for (i in 0 until 12) canvas.drawArc(arc, -rot * 0.5f + i * 30f, 14f, false, ring)
    }

    /** Crops any portrait into a circle so photos and AI images sit cleanly inside the ring. */
    private fun circular(src: Bitmap): Bitmap {
        val size = minOf(src.width, src.height, 384)
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        c.drawCircle(size / 2f, size / 2f, size / 2f, p)
        p.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        val side = minOf(src.width, src.height)
        c.drawBitmap(src, Rect((src.width - side) / 2, (src.height - side) / 2, (src.width + side) / 2, (src.height + side) / 2), Rect(0, 0, size, size), p)
        return out
    }

    private fun withAlpha(color: Int, alpha: Int) =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
}
