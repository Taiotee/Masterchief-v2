package com.masterchief.v2.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.masterchief.v2.net.NetHealth
import com.masterchief.v2.net.NetRules.Level
import com.masterchief.v2.ui.components.HoloButton
import com.masterchief.v2.ui.components.HudPanel
import com.masterchief.v2.ui.theme.Spartan
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private fun colour(l: Level): Color = when (l) {
    Level.GOOD -> Spartan.Ok
    Level.SLOW -> Spartan.Visorgold
    Level.WEAK, Level.NONE -> Spartan.Danger
    Level.UNKNOWN -> Spartan.TextDim
}

/** How the internet is right now, under the name in a chat. Looks again every minute while the chat is open. Tap for the full test. */
@Composable
internal fun NetLine(busy: Boolean) {
    val r by NetHealth.now.collectAsState()
    val scope = rememberCoroutineScope()
    var testing by remember { mutableStateOf(false) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(busy, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                // waiting for an answer: look sooner, so a wait has an explanation
                if (busy) delay(6_000)
                runCatching { NetHealth.quick(if (busy) 15_000 else 45_000) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                delay(if (busy) 15_000 else 60_000)
            }
        }
    }
    Text(
        when {
            testing -> "INTERNET // TESTING…"
            r.level == Level.UNKNOWN -> "INTERNET // CHECKING…"
            r.level == Level.NONE -> "✕ NO INTERNET"
            else -> "INTERNET // ${r.level.label}" + (r.delay?.let { " · $it ms" } ?: "")
        },
        style = MaterialTheme.typography.labelSmall, color = colour(r.level),
        modifier = Modifier.clickable(enabled = !testing) { testing = true; scope.launch { try { NetHealth.test() } finally { testing = false } } }
    )
}

/** Systems → AI & memory → Connections: the speed test. */
@Composable
internal fun NetPanel() {
    val r by NetHealth.now.collectAsState()
    val scope = rememberCoroutineScope()
    var step by remember { mutableStateOf("") }
    HudPanel(title = "Internet check", accent = Spartan.Holo) {
        Text("INTERNET: ${r.level.label}", style = MaterialTheme.typography.titleSmall, color = colour(r.level))
        Text(
            step.ifBlank { if (r.level == Level.UNKNOWN) "See whether a problem is your internet or Spartan. Uses about 150 KB." else NetHealth.report(r) },
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
        Spacer(Modifier.height(6.dp))
        HoloButton(if (step.isBlank()) "Test my internet" else "Testing…", Modifier.fillMaxWidth(), enabled = step.isBlank()) {
            step = "Starting…"
            scope.launch { try { NetHealth.test { step = it } } finally { step = "" } }
        }
        Spacer(Modifier.height(4.dp))
        Text("You can also ask “check my internet”. Each chat shows the connection under the name; tap it to test.", style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
    }
}
