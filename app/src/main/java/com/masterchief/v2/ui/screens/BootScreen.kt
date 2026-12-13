package com.masterchief.v2.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.sound.Sfx
import com.masterchief.v2.ui.components.CortanaHologram
import com.masterchief.v2.ui.components.HoloState
import com.masterchief.v2.ui.components.HudBackground
import com.masterchief.v2.ui.components.SegmentBar
import com.masterchief.v2.ui.theme.Spartan
import kotlinx.coroutines.delay

private val bootLines = listOf(
    "SPARTAN OS // KERNEL HANDSHAKE",
    "MJOLNIR LINK .......... OK",
    "NEURAL INTERFACE ...... OK",
    "AI CORE ............... ONLINE",
    "CORTANA ............... AWAKE",
    "MASTER CHIEF .......... STANDING BY",
)

@Composable
fun BootScreen(onDone: () -> Unit) {
    val progress = remember { Animatable(0f) }
    var shown by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        com.masterchief.v2.sound.BootMusic.play(SpartanApp.instance)
        for (i in bootLines.indices) {
            delay(330)
            shown = i + 1
            progress.animateTo((i + 1f) / bootLines.size, tween(300, easing = LinearEasing))
        }
        delay(500)
        onDone()
    }
    HudBackground(
        Modifier.clickable(remember { MutableInteractionSource() }, null) { onDone() }
    ) {
        Column(
            Modifier.fillMaxSize().padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(Modifier.size(220.dp).alpha(0.3f + 0.7f * progress.value)) {
                CortanaHologram(HoloState.THINKING, Modifier.fillMaxSize())
            }
            Spacer(Modifier.height(28.dp))
            Text("SPARTAN OS", style = MaterialTheme.typography.displayLarge, color = Spartan.Text)
            Text("MASTERCHIEF // V2", style = MaterialTheme.typography.titleSmall, color = Spartan.Visorgold)
            Spacer(Modifier.height(28.dp))
            SegmentBar(progress.value, Modifier.fillMaxWidth(), Spartan.Holo, 24)
            Spacer(Modifier.height(16.dp))
            Column(Modifier.fillMaxWidth().height(130.dp)) {
                bootLines.take(shown).forEach {
                    Text("> $it", style = MaterialTheme.typography.labelMedium, color = Spartan.Holo.copy(alpha = 0.85f))
                }
            }
            Text("TAP TO SKIP", style = MaterialTheme.typography.labelSmall, color = Spartan.TextDim)
        }
    }
}
