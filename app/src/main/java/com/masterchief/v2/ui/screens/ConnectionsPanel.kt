package com.masterchief.v2.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.ai.ApiSwitch
import com.masterchief.v2.sound.Sfx
import com.masterchief.v2.ui.components.HudPanel
import com.masterchief.v2.ui.theme.Spartan

/** One switch per outside service: off means Spartan never contacts it. */
@Composable
fun ConnectionsPanel() {
    val state by ApiSwitch.state.collectAsState()
    val off = ApiSwitch.Api.entries.count { state[it] == false }
    NetPanel()
    Spacer(Modifier.height(10.dp))
    HudPanel(title = "Connections", accent = Spartan.HoloViolet) {
        Text(
            "Switch any outside service off and Spartan stops contacting it at once — nothing is sent to it until you switch it back on. " +
                "Your keys and settings are kept. Features that need a switched-off service will say so instead of working.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
        Spacer(Modifier.height(6.dp))
        Text(
            if (off == 0) "ALL CONNECTIONS ON" else "$off SWITCHED OFF",
            style = MaterialTheme.typography.labelMedium, color = if (off == 0) Spartan.Ok else Spartan.Visorgold
        )
        Spacer(Modifier.height(4.dp))
        ApiSwitch.Api.entries.forEach { api ->
            val on = state[api] ?: true
            Row(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(Modifier.weight(1f)) {
                    Text(api.label.uppercase(), style = MaterialTheme.typography.titleSmall, color = if (on) Spartan.Text else Spartan.TextDim)
                    Text(api.what, style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
                }
                Switch(
                    checked = on,
                    onCheckedChange = {
                        ApiSwitch.set(api, it)
                        runCatching { SpartanApp.instance.sounds.play(if (it) Sfx.WAKE else Sfx.TICK, 0.4f) }
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Spartan.Void, checkedTrackColor = Spartan.Holo,
                        uncheckedThumbColor = Spartan.TextDim, uncheckedTrackColor = Spartan.Panel, uncheckedBorderColor = Spartan.TextDim,
                    )
                )
            }
        }
    }
}
