package com.masterchief.v2.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.masterchief.v2.ui.theme.Spartan

/** Path of a rectangle with angled (cut) top-left and bottom-right corners. */
fun cutCornerPath(size: Size, cut: Float): Path = Path().apply {
    moveTo(cut, 0f)
    lineTo(size.width, 0f)
    lineTo(size.width, size.height - cut)
    lineTo(size.width - cut, size.height)
    lineTo(0f, size.height)
    lineTo(0f, cut)
    close()
}

/** True on a screen with a backdrop picture: panels let more of it show through. */
val LocalSeeThrough = androidx.compose.runtime.staticCompositionLocalOf { false }

/** Glass HUD panel: translucent fill, glowing cut-corner frame and corner brackets. */
@Composable
fun HudPanel(
    modifier: Modifier = Modifier,
    accent: Color = Spartan.Holo,
    title: String? = null,
    trailing: String? = null,
    cut: Dp = 14.dp,
    contentPadding: Dp = 14.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val see = LocalSeeThrough.current
    Column(
        modifier
            .drawBehind {
                val c = cut.toPx()
                val path = cutCornerPath(size, c)
                drawPath(
                    path,
                    Brush.verticalGradient(listOf(Spartan.PanelHi.copy(alpha = if (see) 0.6f else 0.85f), Spartan.Panel.copy(alpha = if (see) 0.4f else 0.6f)))
                )
                // outer glow then crisp line
                drawPath(path, accent.copy(alpha = 0.12f), style = Stroke(width = 6.dp.toPx()))
                drawPath(path, accent.copy(alpha = 0.55f), style = Stroke(width = 1.dp.toPx()))
                // corner brackets
                val b = 16.dp.toPx()
                val w = 2.dp.toPx()
                drawLine(accent, Offset(size.width - b, 0f), Offset(size.width, 0f), w)
                drawLine(accent, Offset(size.width, 0f), Offset(size.width, b), w)
                drawLine(accent, Offset(0f, size.height), Offset(b, size.height), w)
                drawLine(accent, Offset(0f, size.height - b), Offset(0f, size.height), w)
            }
            .padding(contentPadding)
    ) {
        if (title != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(6.dp).background(accent))
                Spacer(Modifier.width(8.dp))
                Text(title.uppercase(), style = MaterialTheme.typography.titleSmall, color = accent)
                Spacer(Modifier.weight(1f))
                if (trailing != null) {
                    Text(trailing, style = MaterialTheme.typography.labelSmall, color = Spartan.TextDim)
                }
            }
            Spacer(Modifier.height(10.dp))
        }
        content()
    }
}

/** Animated background: deep visor gradient, hex grid, moving scan line and faint scan-lines. */
@Composable
fun HudBackground(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val t = rememberInfiniteTransition(label = "bg")
    val scan by t.animateFloat(0f, 1f, infiniteRepeatable(tween(6000, easing = LinearEasing)), label = "scan")
    val pulse by t.animateFloat(0.4f, 1f, infiniteRepeatable(tween(3000), RepeatMode.Reverse), label = "pulse")
    Box(
        modifier
            .fillMaxSize()
            .background(Brush.radialGradient(listOf(Color(0xFF0A2232), Spartan.Visor, Spartan.Void), radius = 1800f))
            .drawWithCache {
                // Geometry is built once per size; only colours/positions change per frame.
                val hex = hexGridPath(size, 26.dp.toPx())
                val lines = scanLinePath(size, 3.dp.toPx())
                onDrawBehind {
                    drawPath(hex, Spartan.Holo.copy(alpha = 0.035f + 0.02f * pulse), style = Stroke(1f))
                    drawPath(lines, Color.Black.copy(alpha = 0.12f), style = Stroke(1f))
                    val sy = scan * size.height
                    drawRect(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Spartan.Holo.copy(alpha = 0.06f), Color.Transparent),
                            startY = sy - 60f, endY = sy + 60f
                        ),
                        topLeft = Offset(0f, sy - 60f), size = Size(size.width, 120f)
                    )
                }
            }
    ) { content() }
}

private fun hexGridPath(size: Size, r: Float): Path {
    val path = Path()
    val h = r * 1.732f
    var row = 0
    var y = 0f
    while (y < size.height + h) {
        var x = if (row % 2 == 0) 0f else r * 1.5f
        while (x < size.width + r * 3) {
            for (i in 0..5) {
                val a = Math.toRadians(60.0 * i)
                val px = x + r * kotlin.math.cos(a).toFloat()
                val py = y + r * kotlin.math.sin(a).toFloat()
                if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            path.close()
            x += r * 3
        }
        y += h / 2
        row++
    }
    return path
}

private fun scanLinePath(size: Size, step: Float): Path {
    val path = Path()
    var y = 0f
    while (y < size.height) {
        path.moveTo(0f, y); path.lineTo(size.width, y)
        y += step
    }
    return path
}

/** Angular glowing button. */
@Composable
fun HoloButton(
    text: String,
    modifier: Modifier = Modifier,
    accent: Color = Spartan.Holo,
    enabled: Boolean = true,
    filled: Boolean = false,
    onClick: () -> Unit,
) {
    val color = if (enabled) accent else Spartan.TextDim.copy(alpha = 0.5f)
    Box(
        modifier
            .height(46.dp)
            .drawBehind {
                val path = cutCornerPath(size, 10.dp.toPx())
                drawPath(path, color.copy(alpha = if (filled) 0.28f else 0.08f))
                drawPath(path, color.copy(alpha = 0.18f), style = Stroke(6.dp.toPx()))
                drawPath(path, color, style = Stroke(1.2.dp.toPx()))
            }
            .clickable(
                enabled = enabled,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text.uppercase(), style = MaterialTheme.typography.labelLarge, color = color)
    }
}

/** Segmented bar gauge (e.g. shield = battery). */
@Composable
fun SegmentBar(value: Float, modifier: Modifier = Modifier, color: Color = Spartan.Holo, segments: Int = 20) {
    Canvas(modifier.height(12.dp).fillMaxWidth()) {
        val gap = 3.dp.toPx()
        val w = (size.width - gap * (segments - 1)) / segments
        val lit = (value.coerceIn(0f, 1f) * segments).toInt()
        for (i in 0 until segments) {
            val x = i * (w + gap)
            val on = i < lit
            val p = Path().apply {
                moveTo(x + 3f, 0f); lineTo(x + w, 0f); lineTo(x + w - 3f, size.height); lineTo(x, size.height); close()
            }
            drawPath(p, if (on) color else color.copy(alpha = 0.12f))
            if (on) drawPath(p, color.copy(alpha = 0.35f), style = Stroke(4f))
        }
    }
}

/** Small "LABEL ..... VALUE" readout line. */
@Composable
fun Readout(label: String, value: String, modifier: Modifier = Modifier, valueColor: Color = Spartan.Text) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label.uppercase(), style = MaterialTheme.typography.labelMedium, color = Spartan.TextDim)
        Text(value, style = MaterialTheme.typography.labelMedium, color = valueColor)
    }
}
