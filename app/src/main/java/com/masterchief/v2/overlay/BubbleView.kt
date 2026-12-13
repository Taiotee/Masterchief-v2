package com.masterchief.v2.overlay

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.cos
import kotlin.math.sin

/** A floating holographic icon drawn in code: Cortana (blue holo core) or Master Chief (green helmet, gold visor). */
@SuppressLint("ViewConstructor")
class BubbleView(context: Context, private val chief: Boolean) : View(context) {

    private val accent = if (chief) Color.parseColor("#7FA650") else Color.parseColor("#4FD8FF")
    private val gold = Color.parseColor("#E8B04A")
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val arc = RectF()
    private var t = 0f

    /** 0 = idle, 1 = active (listening / acting) — brightens and speeds up the animation. */
    var active: Boolean = false
        set(value) { field = value; invalidate() }

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 4000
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
        val pulse = (sin(t * 2 * Math.PI) * 0.5 + 0.5).toFloat()
        val glowAlpha = if (active) 170 else 90

        // Glow
        paint.shader = RadialGradient(cx, cy, r, withAlpha(accent, (glowAlpha * (0.6f + 0.4f * pulse)).toInt()), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, r, paint)
        paint.shader = null

        // Dark disc
        paint.color = Color.parseColor("#E603070B")
        canvas.drawCircle(cx, cy, r * 0.70f, paint)

        // Rotating segmented ring
        ring.strokeWidth = r * 0.07f
        ring.color = accent
        arc.set(cx - r * 0.82f, cy - r * 0.82f, cx + r * 0.82f, cy + r * 0.82f)
        val rot = t * 360f * (if (active) 2f else 1f)
        for (i in 0 until 4) canvas.drawArc(arc, rot + i * 90f, 55f, false, ring)
        ring.strokeWidth = r * 0.025f
        ring.color = withAlpha(accent, 160)
        canvas.drawCircle(cx, cy, r * 0.70f, ring)

        if (chief) drawHelmet(canvas, cx, cy, r) else drawCore(canvas, cx, cy, r, pulse)
    }

    private fun drawCore(canvas: Canvas, cx: Float, cy: Float, r: Float, pulse: Float) {
        val core = r * (0.30f + 0.04f * pulse)
        paint.shader = RadialGradient(cx, cy, core * 1.3f, intArrayOf(Color.WHITE, accent, Color.TRANSPARENT), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, core * 1.3f, paint)
        paint.shader = null
        // hex facet
        val p = Path()
        for (i in 0..5) {
            val a = Math.toRadians(60.0 * i + t * 360.0)
            val x = cx + (cos(a) * core * 0.8f).toFloat()
            val y = cy + (sin(a) * core * 0.8f).toFloat()
            if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
        }
        p.close()
        ring.strokeWidth = r * 0.03f
        ring.color = withAlpha(Color.WHITE, 150)
        canvas.drawPath(p, ring)
    }

    private fun drawHelmet(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val s = r * 0.55f
        val helmet = Path().apply {
            moveTo(cx, cy - s)
            lineTo(cx + s * 0.8f, cy - s * 0.65f)
            lineTo(cx + s * 0.9f, cy + s * 0.15f)
            lineTo(cx + s * 0.55f, cy + s * 0.85f)
            lineTo(cx, cy + s)
            lineTo(cx - s * 0.55f, cy + s * 0.85f)
            lineTo(cx - s * 0.9f, cy + s * 0.15f)
            lineTo(cx - s * 0.8f, cy - s * 0.65f)
            close()
        }
        paint.color = accent
        canvas.drawPath(helmet, paint)
        val visor = Path().apply {
            moveTo(cx - s * 0.7f, cy - s * 0.15f)
            lineTo(cx, cy - s * 0.35f)
            lineTo(cx + s * 0.7f, cy - s * 0.15f)
            lineTo(cx + s * 0.55f, cy + s * 0.25f)
            lineTo(cx, cy + s * 0.35f)
            lineTo(cx - s * 0.55f, cy + s * 0.25f)
            close()
        }
        paint.color = gold
        canvas.drawPath(visor, paint)
        paint.color = withAlpha(Color.WHITE, 140)
        canvas.drawRect(cx - s * 0.5f, cy - s * 0.18f, cx - s * 0.05f, cy - s * 0.1f, paint)
    }

    private fun withAlpha(color: Int, alpha: Int) =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
}
