package com.masterchief.v2.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.masterchief.v2.auto.Discretion
import com.masterchief.v2.conversation.Persona
import com.masterchief.v2.ui.components.HoloButton
import com.masterchief.v2.ui.components.HudPanel
import com.masterchief.v2.ui.components.Readout
import com.masterchief.v2.ui.theme.Spartan
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Systems → Discretion: when Spartan speaks, vibrates or stays quiet. */
@Composable
fun DiscretionPanel() {
    val context = LocalContext.current
    var on by remember { mutableStateOf(Discretion.on(context)) }
    var now by remember { mutableStateOf("Checking…") }
    var change by remember { mutableIntStateOf(0) }
    val logFlow by Discretion.log.collectAsState()
    val decisions = remember(logFlow, change) { Discretion.decisions(context) }
    val learned = remember(change) { Discretion.learned(context) }
    val quietUntil = remember(change) { Discretion.quietUntil(context) }
    val strength = remember { Discretion.hasStrength(context) }
    val fmt = SimpleDateFormat("EEE HH:mm", Locale.getDefault())

    LaunchedEffect(Unit) {
        while (true) {
            now = runCatching { Discretion.sense(context).describe() }.getOrDefault("Couldn't read the sensors")
            delay(2500)
        }
    }

    HudPanel(title = "Discretion", accent = Spartan.Visorgold) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("DECIDE HOW TO TELL ME", style = MaterialTheme.typography.titleSmall, color = Spartan.Text)
                Text(
                    "Spartan judges how important each alert is and where the phone is. In a pocket it never speaks, it " +
                        "vibrates. With earbuds in it speaks important things in your ear. Face down, at night, in a meeting or " +
                        "on Do not disturb only urgent things get through. The rest waits until you unlock.",
                    style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
                )
            }
            Switch(checked = on, onCheckedChange = { on = it; Discretion.setOn(context, it) })
        }
        Spacer(Modifier.height(8.dp))
        Readout("Right now", now, valueColor = Spartan.Holo)
        Readout(
            "Quiet mode",
            if (quietUntil > System.currentTimeMillis()) "until ${fmt.format(Date(quietUntil))} · only ${Discretion.quietAllows(context).label.lowercase()}" else "OFF"
        )
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HoloButton("Only urgent · 2 h", Modifier.weight(1f)) { Discretion.setQuiet(context, 2.0); change++ }
            HoloButton("Normal", Modifier.weight(1f)) { Discretion.setQuiet(context, 0.0); change++ }
        }
        Text(
            "You can also say it: “Cortana, only urgent things until 3”.",
            style = MaterialTheme.typography.labelSmall, color = Spartan.TextDim
        )

        Spacer(Modifier.height(12.dp))
        Text("FEEL THE VIBRATIONS", style = MaterialTheme.typography.titleSmall, color = Spartan.Text)
        Text(
            "Normal: two light taps. Important: three firm pulses. Urgent: long-short-long, repeated once after 30 s if you " +
                "don't look. Cortana is light and quick; Chief heavier and longer." +
                if (strength) "" else " This phone's motor can't vary its strength, so length and rhythm carry the difference.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
        listOf(Persona.CORTANA to "Cortana", Persona.CHIEF to "Chief").forEach { (persona, name) ->
            Spacer(Modifier.height(6.dp))
            Text(name.uppercase(), style = MaterialTheme.typography.labelMedium, color = Spartan.TextDim)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(Discretion.Level.NORMAL, Discretion.Level.IMPORTANT, Discretion.Level.URGENT).forEach { lvl ->
                    HoloButton(lvl.label, Modifier.weight(1f)) { Discretion.vibrate(context, lvl, persona) }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        Text("WHAT IT DECIDED LATELY", style = MaterialTheme.typography.titleSmall, color = Spartan.Text)
        if (decisions.isEmpty()) Text("Nothing yet.", style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
        decisions.take(8).forEach { d ->
            Text(
                "${fmt.format(Date(d.at))} · ${d.title.take(50)} · ${d.level.label}\n   ${d.situation} → ${d.action}",
                style = MaterialTheme.typography.bodySmall,
                color = if (d.level >= Discretion.Level.IMPORTANT) Spartan.Visorgold else Spartan.TextDim
            )
        }

        Spacer(Modifier.height(12.dp))
        Text("WHAT IT HAS LEARNED", style = MaterialTheme.typography.titleSmall, color = Spartan.Text)
        Text(
            "Alerts you keep ignoring move down a level; ones you act on quickly move up. Security and money-leaving alerts " +
                "never drop below Important.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
        if (learned.isEmpty()) Text("Nothing yet.", style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
        learned.sortedByDescending { it.second }.take(10).forEach { (src, sent, acted) ->
            Readout(src.substringAfter(':').replace('_', ' '), "acted on $acted of $sent")
        }
        if (learned.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            HoloButton("Forget what it learned", Modifier.fillMaxWidth()) { Discretion.resetLearning(context); change++ }
        }
    }
}
