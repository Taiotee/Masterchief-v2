package com.masterchief.v2.ui.screens

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.masterchief.v2.ui.components.HoloButton
import com.masterchief.v2.ui.components.HudBackground
import com.masterchief.v2.ui.theme.Spartan

/** Shown when the app lock is on: verify with fingerprint (or PIN) to enter. */
@Composable
fun LockScreen(message: String?, onVerify: () -> Unit) {
    LaunchedEffect(Unit) { onVerify() }
    val t = rememberInfiniteTransition(label = "lock")
    val pulse by t.animateFloat(0.35f, 1f, infiniteRepeatable(tween(1400), RepeatMode.Reverse), label = "pulse")
    val sweep by t.animateFloat(0f, 360f, infiniteRepeatable(tween(3200)), label = "sweep")
    HudBackground {
        Column(
            Modifier.fillMaxSize().padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Canvas(Modifier.size(180.dp)) {
                val c = Offset(size.width / 2, size.height / 2)
                val r = size.minDimension / 2
                drawCircle(Spartan.Visorgold.copy(alpha = 0.25f), r, c, style = Stroke(2.dp.toPx()))
                drawArc(Spartan.Visorgold, sweep, 70f, false, style = Stroke(4.dp.toPx()))
                // fingerprint ridges
                for (i in 1..6) {
                    val rr = r * (0.12f + i * 0.1f)
                    drawArc(
                        Spartan.Holo.copy(alpha = pulse * (1f - i * 0.1f)), 200f + i * 6, 140f - i * 8, false,
                        topLeft = Offset(c.x - rr, c.y - rr), size = androidx.compose.ui.geometry.Size(rr * 2, rr * 2),
                        style = Stroke(2.5.dp.toPx())
                    )
                    drawArc(
                        Spartan.Holo.copy(alpha = pulse * (1f - i * 0.1f)), 20f + i * 6, 130f - i * 8, false,
                        topLeft = Offset(c.x - rr, c.y - rr), size = androidx.compose.ui.geometry.Size(rr * 2, rr * 2),
                        style = Stroke(2.5.dp.toPx())
                    )
                }
            }
            Spacer(Modifier.height(28.dp))
            Text("IDENTITY VERIFICATION", style = MaterialTheme.typography.titleLarge, color = Spartan.Text)
            Spacer(Modifier.height(8.dp))
            Text(
                message ?: "Spartan OS is locked. Confirm it's you.",
                style = MaterialTheme.typography.bodyMedium, color = if (message != null) Spartan.Danger else Spartan.TextDim,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(24.dp))
            HoloButton("Verify identity", Modifier.fillMaxWidth(), accent = Spartan.Visorgold, filled = true, onClick = onVerify)
        }
    }
}
