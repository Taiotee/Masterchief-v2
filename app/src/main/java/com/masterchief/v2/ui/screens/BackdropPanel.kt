package com.masterchief.v2.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.data.BackdropStore
import com.masterchief.v2.data.BackdropStore.Screen
import com.masterchief.v2.sound.Sfx
import com.masterchief.v2.ui.components.HoloButton
import com.masterchief.v2.ui.components.HudPanel
import com.masterchief.v2.ui.theme.Spartan
import kotlinx.coroutines.launch

/** Systems → Look & feel → Backdrops: a picture behind each main screen. */
@Composable
fun BackdropPanel() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val v by BackdropStore.version.collectAsState()
    var on by remember(v) { mutableStateOf(BackdropStore.on(context)) }
    var dim by remember(v) { mutableStateOf(BackdropStore.dim(context)) }
    val status = remember { mutableStateMapOf<Screen, String>() }
    var target by remember { mutableStateOf(Screen.COMMAND) }
    var allBusy by remember { mutableStateOf(false) }
    var allStatus by remember { mutableStateOf<String?>(null) }
    val pickAll = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            allStatus = "Importing…"
            runCatching { BackdropStore.fromGalleryForAll(context, uri) }
                .onSuccess { allStatus = null }
                .onFailure { allStatus = "⚠ ${it.message ?: "Couldn't use that picture"}" }
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            status[target] = "Importing…"
            runCatching { BackdropStore.fromGallery(context, target, uri) }
                .onSuccess { status.remove(target) }
                .onFailure { status[target] = "⚠ ${it.message ?: "Couldn't use that picture"}" }
        }
    }
    suspend fun make(s: Screen) {
        status[s] = "Generating… up to a minute"
        runCatching { BackdropStore.generate(context, s) }
            .onSuccess { status.remove(s); runCatching { SpartanApp.instance.sounds.play(Sfx.REPLY) } }
            .onFailure { status[s] = "⚠ ${it.message ?: "Generation failed"}" }
    }

    HudPanel(title = "Backdrops", accent = Spartan.Holo) {
        Text(
            "A full-screen picture behind the panels. Pick one of your own pictures for every screen at once, or a different one per " +
                "screen — or generate original artwork with your Gemini key. Screens without a picture keep the normal HUD background.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("SHOW BACKDROPS", style = MaterialTheme.typography.titleSmall, color = Spartan.Text, modifier = Modifier.weight(1f))
            Switch(
                checked = on, onCheckedChange = { on = it; BackdropStore.setOn(context, it) },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Spartan.Void, checkedTrackColor = Spartan.Holo,
                    uncheckedThumbColor = Spartan.TextDim, uncheckedTrackColor = Spartan.Panel, uncheckedBorderColor = Spartan.TextDim,
                )
            )
        }
        if (!on) return@HudPanel
        Text("DARKEN  ${(dim * 100).toInt()}%", style = MaterialTheme.typography.labelMedium, color = Spartan.TextDim)
        Slider(
            value = dim, onValueChange = { dim = it }, onValueChangeFinished = { BackdropStore.setDim(context, dim) },
            valueRange = 0f..0.9f,
            colors = SliderDefaults.colors(thumbColor = Spartan.Holo, activeTrackColor = Spartan.Holo, inactiveTrackColor = Spartan.Panel)
        )
        HoloButton("One picture for all screens", Modifier.fillMaxWidth(), filled = true) { pickAll.launch("image/*") }
        allStatus?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = if (it.startsWith("⚠")) Spartan.Danger else Spartan.TextDim) }
        Spacer(Modifier.height(8.dp))
        HoloButton(if (allBusy) "Generating all…" else "Generate all five", Modifier.fillMaxWidth(), accent = Spartan.HoloViolet, enabled = !allBusy) {
            allBusy = true
            scope.launch { Screen.entries.forEach { make(it) }; allBusy = false }
        }
        Spacer(Modifier.height(10.dp))
        Screen.entries.forEach { s ->
            val custom = remember(s, v) { BackdropStore.load(context, s) }
            val glow: android.graphics.Bitmap? = null
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(54.dp).height(96.dp).border(1.dp, Spartan.Holo.copy(alpha = 0.5f))) {
                    val bmp = custom ?: glow
                    if (bmp != null) Image(
                        bmp.asImageBitmap(), null,
                        if (custom == null) Modifier.size(54.dp, 96.dp).blur(4.dp) else Modifier.size(54.dp, 96.dp),
                        contentScale = ContentScale.Crop, alpha = if (custom == null) 0.6f else 1f
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(s.label.uppercase(), style = MaterialTheme.typography.titleSmall, color = Spartan.Text)
                    Text(
                        status[s] ?: if (custom != null) "Your picture" else "No picture (HUD background)",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (status[s]?.startsWith("⚠") == true) Spartan.Danger else Spartan.TextDim
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        HoloButton("Gallery", Modifier.weight(1f), accent = Spartan.HoloViolet) { target = s; pick.launch("image/*") }
                        HoloButton("Generate", Modifier.weight(1f), enabled = status[s]?.startsWith("Gen") != true) { scope.launch { make(s) } }
                    }
                    if (custom != null) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        HoloButton("Use on all", Modifier.weight(1f), accent = Spartan.TextDim) { BackdropStore.copyToAll(context, s) }
                        HoloButton("Remove", Modifier.weight(1f), accent = Spartan.Danger) { BackdropStore.reset(context, s) }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}
