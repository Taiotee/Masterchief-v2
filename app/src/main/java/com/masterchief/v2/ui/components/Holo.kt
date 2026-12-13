package com.masterchief.v2.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import com.masterchief.v2.ui.theme.Spartan
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

enum class HoloState { IDLE, LISTENING, THINKING, SPEAKING }

/**
 * Cortana's holographic presence: a glowing core inside rotating segmented rings,
 * orbiting data particles and a voice-reactive waveform ring. Every state looks different.
 */
@Composable
fun CortanaHologram(state: HoloState, modifier: Modifier = Modifier) {
    val t = rememberInfiniteTransition(label = "cortana")
    val spin by t.animateFloat(0f, 360f, infiniteRepeatable(tween(14000, easing = LinearEasing)), label = "spin")
    val spinFast by t.animateFloat(360f, 0f, infiniteRepeatable(tween(5000, easing = LinearEasing)), label = "spin2")
    val breathe by t.animateFloat(0f, 1f, infiniteRepeatable(tween(2400), RepeatMode.Reverse), label = "breathe")
    val phase by t.animateFloat(0f, (2 * PI).toFloat(), infiniteRepeatable(tween(1200, easing = LinearEasing)), label = "wave")

    val energy by animateFloatAsState(
        when (state) {
            HoloState.IDLE -> 0.25f
            HoloState.LISTENING -> 0.6f
            HoloState.THINKING -> 0.75f
            HoloState.SPEAKING -> 1f
        }, tween(600), label = "energy"
    )
    val accent = when (state) {
        HoloState.THINKING -> Spartan.HoloViolet
        HoloState.LISTENING -> Spartan.Ok
        else -> Spartan.Holo
    }
    val particles = remember { List(46) { Triple(Random.nextFloat(), Random.nextFloat(), Random.nextFloat()) } }

    Canvas(modifier) {
        val c = center
        val r = size.minDimension / 2f

        // Ambient glow
        drawCircle(
            Brush.radialGradient(
                listOf(accent.copy(alpha = 0.35f + 0.2f * breathe * energy), Color.Transparent),
                center = c, radius = r
            ), radius = r, center = c
        )

        // Outer segmented ring
        rotate(spin, c) {
            val segs = 36
            for (i in 0 until segs) {
                if (i % 6 == 5) continue
                val sweep = 360f / segs * 0.6f
                drawArc(
                    accent.copy(alpha = 0.55f), i * 360f / segs, sweep, false,
                    topLeft = Offset(c.x - r * 0.92f, c.y - r * 0.92f), size = Size(r * 1.84f, r * 1.84f),
                    style = Stroke(r * 0.025f)
                )
            }
        }
        // Inner counter-rotating arcs
        rotate(spinFast, c) {
            for (k in 0 until 3) {
                drawArc(
                    accent.copy(alpha = 0.8f), k * 120f, 70f + 20f * energy, false,
                    topLeft = Offset(c.x - r * 0.72f, c.y - r * 0.72f), size = Size(r * 1.44f, r * 1.44f),
                    style = Stroke(r * 0.018f, cap = StrokeCap.Round)
                )
            }
        }
        // Tick marks
        rotate(-spin * 0.5f, c) {
            for (i in 0 until 60) {
                val a = (i * 6f) * PI.toFloat() / 180f
                val len = if (i % 5 == 0) 0.07f else 0.035f
                drawLine(
                    accent.copy(alpha = 0.35f),
                    Offset(c.x + cos(a) * r * 0.80f, c.y + sin(a) * r * 0.80f),
                    Offset(c.x + cos(a) * r * (0.80f - len), c.y + sin(a) * r * (0.80f - len)),
                    strokeWidth = 2f
                )
            }
        }

        // Voice waveform ring
        val wave = Path()
        val base = r * 0.52f
        val steps = 120
        for (i in 0..steps) {
            val a = i / steps.toFloat() * 2f * PI.toFloat()
            val amp = r * 0.05f * energy *
                (sin(a * 6 + phase) * 0.6f + sin(a * 11 - phase * 2) * 0.4f)
            val rr = base + amp
            val x = c.x + cos(a) * rr
            val y = c.y + sin(a) * rr
            if (i == 0) wave.moveTo(x, y) else wave.lineTo(x, y)
        }
        wave.close()
        drawPath(wave, accent.copy(alpha = 0.25f), style = Stroke(r * 0.04f))
        drawPath(wave, accent, style = Stroke(r * 0.012f))

        // Particles orbiting
        particles.forEach { (a0, d0, s0) ->
            val a = (a0 * 360f + spin * (0.5f + s0)) * PI.toFloat() / 180f
            val d = r * (0.3f + d0 * 0.62f)
            drawCircle(
                accent.copy(alpha = 0.25f + 0.6f * s0 * energy),
                radius = 1.2f + 2.5f * s0,
                center = Offset(c.x + cos(a) * d, c.y + sin(a) * d)
            )
        }

        // Core
        val core = r * (0.26f + 0.03f * breathe + 0.04f * energy)
        drawCircle(
            Brush.radialGradient(
                listOf(Color.White, accent, accent.copy(alpha = 0.2f), Color.Transparent),
                center = c, radius = core * 1.4f
            ), radius = core * 1.4f, center = c
        )
        // Hex facet over the core
        val hex = Path()
        for (i in 0..5) {
            val a = (60f * i + spin) * PI.toFloat() / 180f
            val p = Offset(c.x + cos(a) * core * 0.75f, c.y + sin(a) * core * 0.75f)
            if (i == 0) hex.moveTo(p.x, p.y) else hex.lineTo(p.x, p.y)
        }
        hex.close()
        drawPath(hex, Color.White.copy(alpha = 0.5f), style = Stroke(2f))
    }
}

/** Master Chief's motion tracker: rotating sweep with fading contacts (alerts). */
@Composable
fun MotionTracker(contacts: Int, modifier: Modifier = Modifier, color: Color = Spartan.Armor) {
    val t = rememberInfiniteTransition(label = "radar")
    val sweep by t.animateFloat(0f, 360f, infiniteRepeatable(tween(3200, easing = LinearEasing)), label = "sweep")
    val blips = remember(contacts) { List(contacts.coerceAtMost(8)) { Random.nextFloat() * 360f to (0.3f + Random.nextFloat() * 0.6f) } }
    Canvas(modifier) {
        val c = center
        val r = size.minDimension / 2f
        drawCircle(color.copy(alpha = 0.08f), r, c)
        for (k in 1..3) drawCircle(color.copy(alpha = 0.35f), r * k / 3f, c, style = Stroke(1.5f))
        drawLine(color.copy(alpha = 0.25f), Offset(c.x - r, c.y), Offset(c.x + r, c.y), 1f)
        drawLine(color.copy(alpha = 0.25f), Offset(c.x, c.y - r), Offset(c.x, c.y + r), 1f)
        rotate(sweep, c) {
            drawArc(
                Brush.sweepGradient(listOf(Color.Transparent, Color.Transparent, color.copy(alpha = 0.55f)), center = c),
                -60f, 60f, true, topLeft = Offset(c.x - r, c.y - r), size = Size(r * 2, r * 2)
            )
            drawLine(color, c, Offset(c.x + r, c.y), 2f)
        }
        blips.forEach { (deg, dist) ->
            val since = ((sweep - deg) % 360f + 360f) % 360f
            val alpha = (1f - since / 360f).coerceIn(0f, 1f)
            val a = deg * PI.toFloat() / 180f
            val p = Offset(c.x + cos(a) * r * dist, c.y + sin(a) * r * dist)
            drawCircle(Spartan.Visorgold.copy(alpha = 0.25f * alpha), 9f, p)
            drawCircle(Spartan.Visorgold.copy(alpha = alpha), 4f, p)
        }
    }
}
