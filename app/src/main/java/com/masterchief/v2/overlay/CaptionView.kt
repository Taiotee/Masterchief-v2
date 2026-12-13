package com.masterchief.v2.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import com.masterchief.v2.R
import com.masterchief.v2.conversation.Persona

/** HUD caption card shown at the top of the screen during a hands-free conversation. */
@SuppressLint("ViewConstructor")
class CaptionView(context: Context) : LinearLayout(context) {
    private val d = resources.displayMetrics.density
    private val title = TextView(context)
    private val body = TextView(context)
    private val bg = GradientDrawable().apply {
        cornerRadius = 6 * d
        setColor(Color.argb(235, 3, 9, 14))
    }

    init {
        orientation = VERTICAL
        background = bg
        setPadding((16 * d).toInt(), (12 * d).toInt(), (16 * d).toInt(), (14 * d).toInt())
        title.typeface = ResourcesCompat.getFont(context, R.font.orbitron_bold)
        title.textSize = 11f
        title.letterSpacing = 0.15f
        body.typeface = ResourcesCompat.getFont(context, R.font.rajdhani_medium)
        body.textSize = 17f
        body.setTextColor(Color.parseColor("#D9F4FF"))
        body.maxLines = 7
        body.ellipsize = TextUtils.TruncateAt.END
        addView(title)
        addView(body)
        gravity = Gravity.START
    }

    fun show(persona: Persona, status: String, text: String) {
        val accent = if (persona == Persona.CORTANA) Color.parseColor("#4FD8FF") else Color.parseColor("#7FA650")
        bg.setStroke((1.5f * d).toInt(), accent)
        title.setTextColor(accent)
        title.text = "${if (persona == Persona.CORTANA) "CORTANA" else "MASTER CHIEF"} // $status"
        body.text = text
        body.visibility = if (text.isBlank()) GONE else VISIBLE
    }
}
