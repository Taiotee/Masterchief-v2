package com.masterchief.v2.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.masterchief.v2.ai.Provider
import com.masterchief.v2.ai.Role
import com.masterchief.v2.data.SpartanSettings
import com.masterchief.v2.device.BatteryState
import com.masterchief.v2.device.DeviceStatus
import com.masterchief.v2.ui.components.CortanaHologram
import com.masterchief.v2.ui.components.HoloButton
import com.masterchief.v2.ui.components.HoloState
import com.masterchief.v2.ui.components.HudPanel
import com.masterchief.v2.ui.components.MotionTracker
import com.masterchief.v2.ui.components.Readout
import com.masterchief.v2.ui.components.SegmentBar
import com.masterchief.v2.ui.theme.Spartan
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class Objective(val text: String, val done: Boolean)

@Composable
fun CommandScreen(
    settings: SpartanSettings,
    holo: HoloState,
    overlayGranted: Boolean,
    onTalk: () -> Unit,
    onChief: () -> Unit,
    onSystems: () -> Unit,
    onWeb: () -> Unit = {},
) {
    val context = LocalContext.current
    val battery by remember { DeviceStatus.battery(context) }.collectAsState(initial = BatteryState(0, false, 0f))
    var now by remember { mutableStateOf(Date()) }
    LaunchedEffect(Unit) { while (true) { now = Date(); delay(1000) } }

    val resume = rememberResumeTick()
    val intelOn = remember(resume) { com.masterchief.v2.phone.Capability.entries.count { it.granted(context) } >= 3 }

    val objectives = listOf(
        Objective("Link an AI provider (OpenRouter, Gemini or Local)", Provider.entries.any { settings.isConfigured(it) }),
        Objective("Assign Cortana's mind model", settings.choices[Role.CORTANA] != null),
        Objective("Assign Master Chief's operator model", settings.choices[Role.CHIEF] != null),
        Objective("Set a backup model", settings.choices[Role.BACKUP] != null),
        Objective("Deploy floating icons", settings.overlayOn && overlayGranted),
        Objective("Grant phone intel (Systems → Permissions & startup → Phone Access)", intelOn),
    )
    val pending = objectives.count { !it.done }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Top status strip
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column {
                Text(SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(now), style = MaterialTheme.typography.headlineMedium, color = Spartan.Text)
                Text(SimpleDateFormat("EEE dd MMM yyyy", Locale.getDefault()).format(now).uppercase(), style = MaterialTheme.typography.labelMedium, color = Spartan.TextDim)
            }
            Spacer(Modifier.weight(1f))
            Column(horizontalAlignment = Alignment.End) {
                Text("SPARTAN OS", style = MaterialTheme.typography.titleMedium, color = Spartan.Holo)
                Text("ALL SYSTEMS NOMINAL", style = MaterialTheme.typography.labelSmall, color = Spartan.Ok)
            }
        }

        // Ask anything — online answers
        CommandAsk(onOpenWeb = onWeb)

        // Shield (battery)
        HudPanel(title = "Shield", trailing = if (battery.charging) "RECHARGING" else "${battery.temperatureC}°C", accent = shieldColor(battery.percent)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${battery.percent}%", style = MaterialTheme.typography.headlineMedium, color = shieldColor(battery.percent))
                Spacer(Modifier.width(14.dp))
                SegmentBar(battery.percent / 100f, Modifier.weight(1f), shieldColor(battery.percent))
            }
        }

        IntelPanel(onSetup = onSystems)

        // Cortana
        HudPanel(title = "Cortana", trailing = statusText(holo)) {
            Box(Modifier.fillMaxWidth().height(240.dp), contentAlignment = Alignment.Center) {
                CortanaHologram(holo, Modifier.size(230.dp))
            }
            Text(
                cortanaLine(settings, pending),
                style = MaterialTheme.typography.bodyLarge, color = Spartan.Text,
            )
            Spacer(Modifier.height(12.dp))
            HoloButton("Talk to Cortana", Modifier.fillMaxWidth(), filled = true, onClick = onTalk)
        }

        // Master Chief
        HudPanel(title = "Master Chief", accent = Spartan.Armor, trailing = "OBJECTIVES ${objectives.size - pending}/${objectives.size}") {
            Row {
                MotionTracker(pending, Modifier.size(120.dp))
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    objectives.forEach { o ->
                        Text(
                            (if (o.done) "■ " else "□ ") + o.text,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (o.done) Spartan.Armor else Spartan.Text,
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                HoloButton("Brief Chief", Modifier.weight(1f), accent = Spartan.Armor, onClick = onChief)
                HoloButton("Systems", Modifier.weight(1f), accent = Spartan.Visorgold, onClick = onSystems)
            }
        }

        // AI core
        HudPanel(title = "AI Core", accent = Spartan.HoloViolet) {
            Role.entries.forEach { role ->
                val c = settings.choices[role]
                Readout(role.label.substringBefore(" —"), c?.let { "${it.provider.label} · ${it.label}" } ?: "UNASSIGNED",
                    valueColor = if (c == null) Spartan.Danger else Spartan.Text)
                Spacer(Modifier.height(4.dp))
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

private fun shieldColor(p: Int) = when {
    p <= 15 -> Spartan.Danger
    p <= 35 -> Spartan.Visorgold
    else -> Spartan.Holo
}

private fun statusText(h: HoloState) = when (h) {
    HoloState.IDLE -> "STANDING BY"
    HoloState.LISTENING -> "LISTENING"
    HoloState.THINKING -> "PROCESSING"
    HoloState.SPEAKING -> "TRANSMITTING"
}

private fun cortanaLine(s: SpartanSettings, pending: Int): String = when {
    Provider.entries.none { s.isConfigured(it) } ->
        "I'm awake, but I need a mind to think with. Link OpenRouter, Gemini or a local AI in Systems."
    s.choices[Role.CORTANA] == null -> "Provider linked. Pick my model in Systems → AI & memory → AI Core and we're in business."
    pending > 0 -> "Core online. Chief has $pending setup objective${if (pending == 1) "" else "s"} left — no rush."
    else -> "All systems green. What do you need, Spartan?"
}
