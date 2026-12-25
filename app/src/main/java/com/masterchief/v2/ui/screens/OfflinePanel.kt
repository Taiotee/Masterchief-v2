package com.masterchief.v2.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.masterchief.v2.local.LearnRules
import com.masterchief.v2.local.Learned
import com.masterchief.v2.local.Offline
import com.masterchief.v2.local.Reflex
import com.masterchief.v2.ui.components.HoloButton
import com.masterchief.v2.ui.components.HudPanel
import com.masterchief.v2.ui.theme.Spartan

/** Systems → AI & memory → On this phone: commands Spartan carries out without the AI, and the words it has learned. */
@Composable
internal fun OfflinePanel() {
    val c = LocalContext.current.applicationContext
    val mode by remember { Offline.mode(c) }.collectAsState()
    val learned by remember { Learned.all(c) }.collectAsState()
    HudPanel(title = "Offline commands", accent = Spartan.Holo) {
        Text(Reflex.HELP, style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
        Spacer(Modifier.height(8.dp))
        Text("DO CLEAR COMMANDS WITHOUT THE AI", style = MaterialTheme.typography.titleSmall, color = Spartan.Text)
        Offline.Mode.entries.forEach { m ->
            val on = m == mode
            Column(Modifier.fillMaxWidth().clickable { Offline.setMode(c, m) }.padding(vertical = 6.dp)) {
                Text((if (on) "◉ " else "○ ") + m.label, style = MaterialTheme.typography.titleSmall, color = if (on) Spartan.Holo else Spartan.Text)
                Text(m.what, style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
            }
        }
        Text(
            "Reminders, alarms and timers are read back and saved only after you say yes. Messages still need the internet and your spoken approval. " +
                "Voice needs the wake word's voice file (Systems → Voice & sound → Voice).",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
    }
    Spacer(Modifier.height(10.dp))
    HudPanel(title = "Learned from you", accent = Spartan.HoloViolet, trailing = "${learned.size}") {
        Text(
            "When the AI carries out a simple command well, Spartan remembers your words for it. After one success it can do it without internet; " +
                "after two it does it at once. Only opening apps, night/drive mode, brightness and Do Not Disturb can be learned. This list stays on your phone. " +
                "Say “that's wrong” to make it stop using the last one.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
        learned.take(60).forEach { e ->
            Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("“${e.phrase}”", style = MaterialTheme.typography.titleSmall, color = Spartan.Text)
                    Text(
                        e.what + " · " + when {
                            LearnRules.usable(e.times, false) -> "done at once"
                            LearnRules.usable(e.times, true) -> "without internet"
                            else -> "stopped: you said it was wrong"
                        },
                        style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
                    )
                }
                Text("FORGET", Modifier.clickable { Learned.forget(c, e.phrase) }.padding(10.dp), style = MaterialTheme.typography.labelMedium, color = Spartan.Danger)
            }
        }
        if (learned.isEmpty()) Text("Nothing yet.", Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
        else {
            Spacer(Modifier.height(6.dp))
            HoloButton("Forget all", Modifier.fillMaxWidth(), accent = Spartan.Danger) { Learned.forgetAll(c) }
        }
    }
}
