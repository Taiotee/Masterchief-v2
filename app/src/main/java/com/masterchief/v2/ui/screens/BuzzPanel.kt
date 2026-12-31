package com.masterchief.v2.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.masterchief.v2.auto.Buzzes
import com.masterchief.v2.auto.Incoming
import com.masterchief.v2.auto.Pocket
import com.masterchief.v2.ui.components.HoloButton
import com.masterchief.v2.ui.components.Readout
import com.masterchief.v2.ui.theme.Spartan

/** What each buzz means: feel it, change it, switch it off. */
@Composable
internal fun BuzzPanel(accent: androidx.compose.ui.graphics.Color, tick: Int) {
    val c = LocalContext.current.applicationContext
    var change by remember { mutableIntStateOf(0) }
    var open by remember { mutableStateOf(false) }
    val on = remember(change) { Incoming.on(c) }
    AutoToggle("Different buzzes for what's coming in", "Know without looking: messages from people, bank alerts and missed calls each buzz their own way, also on silent. " +
        "Two long ones are from Spartan OS itself. Promotions and muted chats don't, and nothing does in Do Not Disturb or your quiet hours.", on) { Incoming.setOn(c, it); change++ }
    HoloButton(if (open) "Close" else "What each buzz means", Modifier.fillMaxWidth(), accent = accent) { open = !open }
    if (open) {
        val beats = remember(change) { Buzzes.Kind.entries.associateWith { Incoming.beat(c, it) } }
        Spacer(Modifier.height(6.dp))
        beats.forEach { (k, b) ->
            Readout(k.label, b.label.uppercase())
            if (k.about.isNotBlank()) Text(k.about, style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HoloButton("Feel it", Modifier.weight(1f), accent = accent, enabled = b != Buzzes.Beat.OFF) { Pocket.buzz(c, k) }
                HoloButton("Change", Modifier.weight(1f), accent = accent) {
                    Incoming.setBeat(c, k, Buzzes.next(b, beats.filterKeys { it != k }.values)); change++
                    Pocket.buzz(c, k)
                }
            }
            Spacer(Modifier.height(6.dp))
        }
        val also = remember(tick, change) { Incoming.alsoVibrate(c) }
        if (on && also.isNotEmpty()) {
            Text("These vibrate by themselves too, which can blur the pattern. Switch off only Vibrate there, not the notifications:", style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
            also.take(8).forEach { (name, page) -> HoloButton(name, Modifier.fillMaxWidth(), accent = Spartan.TextDim) { runCatching { c.startActivity(page) } } }
        }
    }
    Spacer(Modifier.height(8.dp))
}
