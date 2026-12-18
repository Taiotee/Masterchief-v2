package com.masterchief.v2.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.masterchief.v2.auto.Presence
import com.masterchief.v2.auto.ScreenAccess
import com.masterchief.v2.ui.components.HoloButton
import com.masterchief.v2.ui.components.HudPanel
import com.masterchief.v2.ui.components.Readout
import com.masterchief.v2.ui.theme.Spartan
import com.masterchief.v2.voice.WakeWord
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Systems → After a restart: is Spartan coming back by itself, and how to make sure it does. */
@Composable
fun RestartPanel() {
    val context = LocalContext.current
    val tick = rememberResumeTick()
    val r = remember(tick) { Presence.report(context) }
    val screenOn = remember(tick) { ScreenAccess.running() }
    val screenSet = remember(tick) { ScreenAccess.enabledInSettings(context) }
    val selfRestore = remember(tick) { ScreenAccess.canSelfRestore(context) }
    val restored = remember(tick) { ScreenAccess.lastRestored(context) }
    val losses = remember(tick) { ScreenAccess.losses(context) }
    val exits = remember(tick) { com.masterchief.v2.auto.ExitWatch.recent(context) }
    var keepOn by remember { mutableStateOf(ScreenAccess.keepOn(context)) }
    val overlay = remember(tick) { Settings.canDrawOverlays(context) }
    val fmt = SimpleDateFormat("EEE d MMM, HH:mm", Locale.getDefault())
    val cmd = "adb shell pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS"

    HudPanel(title = "After a restart", accent = Spartan.Visorgold) {
        Text(
            "When the phone restarts, Spartan starts by itself as soon as you unlock it: the wake word listens again, " +
                "the floating icons return and screen control is brought back.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
        Spacer(Modifier.height(8.dp))
        Readout("Last restart", fmt.format(Date(r.restartedAt)))
        Readout(
            "Started by itself",
            if (r.startedAt != null) "YES · ${SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(r.startedAt))}" else "NO",
            valueColor = if (r.startedAt != null) Spartan.Ok else Spartan.Danger
        )
        Readout("Wake word", if (WakeWord.isListening) "LISTENING" else "NOT LISTENING", valueColor = if (WakeWord.isListening) Spartan.Ok else Spartan.Visorgold)
        Readout(
            "Screen control",
            when { screenOn -> "ON"; screenSet -> "SWITCHED ON · CONNECTING"; else -> "OFF" },
            valueColor = if (screenOn) Spartan.Ok else Spartan.Danger
        )
        Readout(
            "Auto-restore screen control",
            if (selfRestore) "READY" else "NOT SET UP", valueColor = if (selfRestore) Spartan.Ok else Spartan.Visorgold
        )
        if (restored > 0) Readout("Last restored by Spartan", fmt.format(Date(restored)))
        Readout(
            "Phone switched it off (7 days)",
            if (losses.first == 0) "NEVER" else "${losses.first}× · last ${fmt.format(Date(losses.second))}",
            valueColor = if (losses.first == 0) Spartan.Ok else Spartan.Visorgold
        )
        r.error?.let {
            Spacer(Modifier.height(4.dp))
            Text("⚠ Couldn't start last time: $it", style = MaterialTheme.typography.labelMedium, color = Spartan.Danger)
        }

        Spacer(Modifier.height(12.dp))
        Text("WHAT CLOSED SPARTAN LATELY", style = MaterialTheme.typography.titleSmall, color = Spartan.Text)
        if (exits.isEmpty()) {
            Text("Nothing recorded yet.", style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
        } else {
            exits.forEach { e ->
                Text(
                    "${fmt.format(Date(e.at))} · ${e.reason}",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (e.forced) Spartan.Visorgold else Spartan.TextDim
                )
            }
            if (exits.any { it.forced }) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "Force-closing is what switches screen control off: Android does that to every force-closed app, " +
                        "and no app can stop it. Lock Spartan in Recent apps (open Recents, hold Spartan's card or tap its ⋮, " +
                        "choose Lock) so clearing Recents and the phone's clean-up leave it alone.",
                    style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        Text("1 · LET SPARTAN START BY ITSELF", style = MaterialTheme.typography.titleSmall, color = Spartan.Text)
        Text(
            "ColorOS blocks apps from starting after a restart unless you allow it. Turn ON Spartan OS in Auto launch " +
                "(if this opens the app's page instead: Battery usage → Allow auto launch, and Allow background activity).",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HoloButton("Auto launch", Modifier.weight(1f), accent = Spartan.Visorgold, filled = r.startedAt == null) { Presence.openAutoLaunch(context) }
            HoloButton("App settings", Modifier.weight(1f), accent = Spartan.TextDim) { Presence.openAppSettings(context) }
        }
        if (!overlay) {
            Spacer(Modifier.height(6.dp))
            Text(
                "Also allow \"Display over other apps\" (Systems → Interface → floating icons): after a restart Android only lets Spartan " +
                    "use the microphone once it can show a window, so without it the wake word waits until you open Spartan.",
                style = MaterialTheme.typography.bodySmall, color = Spartan.Visorgold
            )
        }

        Spacer(Modifier.height(12.dp))
        Text("2 · KEEP SCREEN CONTROL ON", style = MaterialTheme.typography.titleSmall, color = Spartan.Text)
        Text(
            "ColorOS switches screen control off when it restarts, and also when it force-closes Spartan (for example " +
                "when you clear recent apps, or to save battery). Spartan checks every minute: if it was switched off, Spartan switches it " +
                "straight back on if it has the permission below; otherwise it notifies you (at most every few hours) with a tap to the switch.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
                Text("KEEP SCREEN CONTROL ON", style = MaterialTheme.typography.titleSmall, color = Spartan.Text)
                Text("Off: Spartan leaves it alone when it's switched off.", style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
            }
            androidx.compose.material3.Switch(
                checked = keepOn, onCheckedChange = { keepOn = it; ScreenAccess.setKeepOn(context, it) },
                colors = androidx.compose.material3.SwitchDefaults.colors(
                    checkedThumbColor = Spartan.Void, checkedTrackColor = Spartan.Holo,
                    uncheckedThumbColor = Spartan.TextDim, uncheckedTrackColor = Spartan.Panel, uncheckedBorderColor = Spartan.TextDim,
                )
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "To stop ColorOS closing Spartan: open Recent apps, press and hold (or pull down on) the Spartan OS card and choose LOCK; " +
                "and in App settings → Battery usage turn on Allow background activity and Allow auto launch.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.Visorgold
        )
        Spacer(Modifier.height(6.dp))
        HoloButton("Accessibility settings", Modifier.fillMaxWidth(), accent = if (screenOn) Spartan.TextDim else Spartan.Danger, filled = !screenOn) {
            runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            if (selfRestore) "✓ Auto-restore is set up: Spartan switches screen control back on by itself after a restart."
            else "To make it switch itself back on with no tapping, give Spartan one extra permission once from a computer " +
                "(USB debugging on, phone plugged in, then run this command). It only lets Spartan turn its own screen control back on; " +
                "it stays until you uninstall the app. No computer? Android's Wireless debugging with a phone ADB app (e.g. LADB or Shizuku) can run it too.",
            style = MaterialTheme.typography.bodySmall, color = if (selfRestore) Spartan.Ok else Spartan.TextDim
        )
        if (!selfRestore) {
            Spacer(Modifier.height(6.dp))
            HudPanel(Modifier.fillMaxWidth(), accent = Spartan.TextDim, contentPadding = 10.dp, cut = 8.dp) {
                SelectionContainer { Text(cmd, style = MaterialTheme.typography.labelMedium, color = Spartan.Text) }
            }
            Spacer(Modifier.height(6.dp))
            HoloButton("Copy command", Modifier.fillMaxWidth(), accent = Spartan.TextDim) { copy(context, cmd) }
        }

        Spacer(Modifier.height(12.dp))
        HoloButton("Start everything now", Modifier.fillMaxWidth(), filled = true) {
            ScreenAccess.restore(context)
            Presence.start(context)
            Toast.makeText(context, "Starting the wake word, icons and screen control", Toast.LENGTH_SHORT).show()
        }
    }
}

private fun copy(c: Context, text: String) {
    c.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("command", text))
    Toast.makeText(c, "Copied", Toast.LENGTH_SHORT).show()
}
