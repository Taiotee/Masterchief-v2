package com.masterchief.v2.ui.screens

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.masterchief.v2.phone.Capability
import com.masterchief.v2.ui.components.HoloButton
import com.masterchief.v2.ui.components.HudPanel
import com.masterchief.v2.ui.theme.Spartan

/** Bumps every time the app comes back to the foreground (e.g. from a Settings screen). */
@Composable
fun rememberResumeTick(): Int {
    var tick by remember { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    return tick
}

private fun open(context: Context, primary: Intent, fallback: Intent) {
    try {
        context.startActivity(primary)
    } catch (_: Exception) {
        runCatching { context.startActivity(fallback) }
    }
}

@Composable
fun PhoneAccessPanel() {
    val context = LocalContext.current
    val tick = rememberResumeTick()
    var refresh by remember { mutableIntStateOf(0) }
    val status = remember(tick, refresh) { Capability.entries.associateWith { it.granted(context) } }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh++ }

    fun grant(c: Capability) {
        val special = c.settingsIntent(context)
        when {
            special != null -> open(
                context, special,
                when (c) {
                    Capability.NOTIFICATIONS -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                    Capability.USAGE -> Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
                    Capability.SCREEN -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    Capability.SYSTEM_SETTINGS -> Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS)
                    Capability.DND -> Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
                    Capability.BACKGROUND -> Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                    else -> Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                }
            )
            else -> launcher.launch(c.permissions.toTypedArray())
        }
    }

    val count = status.values.count { it }
    HudPanel(title = "Phone Access", trailing = "$count/${Capability.entries.size}", accent = Spartan.Armor) {
        Text(
            "What Cortana and Master Chief may read to understand you. They look things up only when a question needs it, " +
                "and only the answer-relevant part is sent to the AI model you chose.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
        Spacer(Modifier.height(10.dp))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Capability.entries.forEach { c ->
                val on = status[c] == true
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            (if (on) "◆ " else "◇ ") + c.label.uppercase(),
                            style = MaterialTheme.typography.titleSmall,
                            color = if (on) Spartan.Armor else Spartan.Text
                        )
                        Text(c.description, style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
                    }
                    Spacer(Modifier.width(10.dp))
                    if (on) {
                        Text("ONLINE", style = MaterialTheme.typography.labelMedium, color = Spartan.Armor)
                    } else {
                        HoloButton("Grant", accent = Spartan.Visorgold) { grant(c) }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        if (status[Capability.SCREEN] != true) {
            Text(
                "SCREEN CONTROL — tap Grant → Downloaded apps (or Installed services) → Spartan OS → turn it on. " +
                    "Android will warn that the app can see and control the screen: that's what lets Master Chief act for you.",
                style = MaterialTheme.typography.bodySmall, color = Spartan.Holo
            )
            Spacer(Modifier.height(8.dp))
        }
        SendingSection(context, screenOn = status[Capability.SCREEN] == true, tick = tick)
        Spacer(Modifier.height(12.dp))
        if (status[Capability.NOTIFICATIONS] != true) {
            Text(
                "ANDROID 13 — if Notification access is greyed out: 1) tap Grant, then tap the greyed-out Spartan OS switch so the " +
                    "“Restricted setting” message appears, tap OK. 2) Only now tap App info below → ⋮ (top-right) → " +
                    "“Allow restricted settings” → confirm. 3) Come back and tap Grant again. The ⋮ option stays hidden until step 1 is done.",
                style = MaterialTheme.typography.bodySmall, color = Spartan.Visorgold
            )
            Spacer(Modifier.height(8.dp))
        }
        HoloButton("App info", Modifier.fillMaxWidth(), accent = Spartan.TextDim) {
            runCatching { context.startActivity(Capability.appInfoIntent(context)) }
        }
    }
}

/** Sending in other apps: who taps Send, when you're asked first, a test in Muse, and proof of the last sends. */
@Composable
private fun SendingSection(context: Context, screenOn: Boolean, tick: Int) {
    var always by remember { mutableStateOf(com.masterchief.v2.screen.SendFlow.alwaysAsk(context)) }
    val history = remember(tick) { com.masterchief.v2.screen.SendFlow.history(context) }
    Text("SENDING IN APPS", style = MaterialTheme.typography.titleSmall, color = Spartan.Text)
    Text(
        "After typing a message, Cortana and Master Chief find the Send button themselves (its label, its icon, or its place beside the " +
            "box), tap it, and check it went — the box clears or the message appears. They ask you to tap Send only if they truly can't " +
            "find it. Sensitive messages (money, codes, ID or personal details, anything emotional or important) come to you first.",
        style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
    )
    Spacer(Modifier.height(6.dp))
    Text("ASK ME BEFORE SENDING", style = MaterialTheme.typography.labelMedium, color = Spartan.TextDim)
    Spacer(Modifier.height(4.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        HoloButton("Sensitive only", Modifier.weight(1f), accent = Spartan.Armor, filled = !always) {
            always = false; com.masterchief.v2.screen.SendFlow.setAlwaysAsk(context, false)
        }
        HoloButton("Every message", Modifier.weight(1f), accent = Spartan.Armor, filled = always) {
            always = true; com.masterchief.v2.screen.SendFlow.setAlwaysAsk(context, true)
        }
    }
    Spacer(Modifier.height(8.dp))
    HoloButton("Test sending in Muse", Modifier.fillMaxWidth(), accent = Spartan.Holo, enabled = screenOn) {
        context.startActivity(
            Intent(context, com.masterchief.v2.MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(com.masterchief.v2.MainActivity.EXTRA_ASK, com.masterchief.v2.screen.SendFlow.testPrompt("Muse"))
                .putExtra(com.masterchief.v2.MainActivity.EXTRA_PERSONA, com.masterchief.v2.MainActivity.OPEN_CHIEF)
        )
    }
    Text(
        if (screenOn) "Master Chief opens Muse, types a test line, taps Send himself and confirms it arrived. The result shows below."
        else "Turn on Screen control above to run the test.",
        style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
    )
    if (history.isNotEmpty()) {
        Spacer(Modifier.height(8.dp))
        Text("LAST SENDS", style = MaterialTheme.typography.labelMedium, color = Spartan.TextDim)
        val fmt = remember { java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.getDefault()) }
        history.take(5).forEach { r ->
            Spacer(Modifier.height(4.dp))
            Text(
                (if (r.ok) "✓ SENT" else "✕ NOT SENT") + " · ${r.app} · ${fmt.format(java.util.Date(r.time))}",
                style = MaterialTheme.typography.labelMedium, color = if (r.ok) Spartan.Armor else Spartan.Visorgold
            )
            Text("“${r.text.take(60)}” — ${r.detail}", style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
        }
    }
}
