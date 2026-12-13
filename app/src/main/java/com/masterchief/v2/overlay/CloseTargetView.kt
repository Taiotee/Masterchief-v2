package com.masterchief.v2.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View

/** The ✕ drop target shown at the bottom of the screen while a floating icon is dragged. */
class CloseTargetView(context: Context) : View(context) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }

    var hot: Boolean = false
        set(value) { if (field != value) { field = value; invalidate() } }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(width, height) / 2f * (if (hot) 1f else 0.82f)
        fill.color = if (hot) Color.argb(230, 255, 77, 94) else Color.argb(200, 3, 7, 11)
        canvas.drawCircle(cx, cy, r, fill)
        line.color = if (hot) Color.WHITE else Color.argb(255, 255, 77, 94)
        line.strokeWidth = r * 0.07f
        canvas.drawCircle(cx, cy, r * 0.94f, line)
        val k = r * 0.32f
        line.strokeWidth = r * 0.1f
        canvas.drawLine(cx - k, cy - k, cx + k, cy + k, line)
        canvas.drawLine(cx + k, cy - k, cx - k, cy + k, line)
    }
}
