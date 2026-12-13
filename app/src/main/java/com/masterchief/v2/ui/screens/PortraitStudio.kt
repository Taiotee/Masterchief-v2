package com.masterchief.v2.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.dp
import com.masterchief.v2.ai.ImageGen
import com.masterchief.v2.ai.Provider
import com.masterchief.v2.data.PortraitOwner
import com.masterchief.v2.data.SpartanSettings
import com.masterchief.v2.ui.components.HoloButton
import com.masterchief.v2.ui.components.HudPanel
import com.masterchief.v2.ui.components.PortraitImage
import com.masterchief.v2.ui.theme.Spartan

@Composable
fun PortraitStudio(
    settings: SpartanSettings,
    status: Map<PortraitOwner, String?>,
    onGenerate: (PortraitOwner, String, Provider, String) -> Unit,
    onGallery: (PortraitOwner, android.net.Uri) -> Unit,
    onReset: (PortraitOwner) -> Unit,
) {
    HudPanel(title = "Portrait Studio", accent = Spartan.Visorgold) {
        Text(
            "Make the floating icons photorealistic: generate a portrait with AI (uses your Gemini or OpenRouter " +
                "key, a few cents per image) or pick any picture from your gallery.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
        Spacer(Modifier.height(12.dp))
        PortraitEditor(PortraitOwner.CORTANA, "Cortana", ImageGen.PROMPT_CORTANA, Spartan.Holo, settings, status[PortraitOwner.CORTANA], onGenerate, onGallery, onReset)
        Spacer(Modifier.height(18.dp))
        PortraitEditor(PortraitOwner.CHIEF, "Master Chief", ImageGen.PROMPT_CHIEF, Spartan.Armor, settings, status[PortraitOwner.CHIEF], onGenerate, onGallery, onReset)
    }
}

@Composable
private fun PortraitEditor(
    owner: PortraitOwner,
    name: String,
    defaultPrompt: String,
    accent: androidx.compose.ui.graphics.Color,
    settings: SpartanSettings,
    status: String?,
    onGenerate: (PortraitOwner, String, Provider, String) -> Unit,
    onGallery: (PortraitOwner, android.net.Uri) -> Unit,
    onReset: (PortraitOwner) -> Unit,
) {
    var open by rememberSaveable(owner) { mutableStateOf(false) }
    var prompt by rememberSaveable(owner) { mutableStateOf(defaultPrompt) }
    val provider = ImageGen.available(settings)
    var model by rememberSaveable(owner, provider) {
        mutableStateOf(if (provider == Provider.OPENROUTER) ImageGen.OPENROUTER_MODEL else ImageGen.GEMINI_MODEL)
    }
    val busy = status != null && !status.startsWith("⚠")
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) onGallery(owner, uri)
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        PortraitImage(owner, Modifier.size(84.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(name.uppercase(), style = MaterialTheme.typography.titleSmall, color = accent)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HoloButton("AI", Modifier.weight(1f), accent = accent, filled = open, enabled = !busy) { open = !open }
                HoloButton("Gallery", Modifier.weight(1f), accent = accent, enabled = !busy) {
                    picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }
                HoloButton("Reset", Modifier.weight(1f), accent = Spartan.TextDim, enabled = !busy) { onReset(owner) }
            }
        }
    }
    if (status != null) {
        Spacer(Modifier.height(6.dp))
        Text(status, style = MaterialTheme.typography.labelMedium, color = if (busy) Spartan.Holo else Spartan.Danger)
    }
    if (open) {
        Spacer(Modifier.height(10.dp))
        if (provider == null) {
            Text("Add a Gemini or OpenRouter key above to generate portraits.", style = MaterialTheme.typography.bodySmall, color = Spartan.Visorgold)
            return
        }
        Text("PROMPT — edit freely", style = MaterialTheme.typography.labelSmall, color = Spartan.TextDim)
        Spacer(Modifier.height(4.dp))
        HudPanel(Modifier.fillMaxWidth(), accent = Spartan.TextDim, contentPadding = 10.dp, cut = 8.dp) {
            BasicTextField(
                prompt, { prompt = it },
                textStyle = MaterialTheme.typography.bodySmall.copy(color = Spartan.Text),
                cursorBrush = SolidColor(accent),
                modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp, max = 200.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        Text("MODEL (${provider.label})", style = MaterialTheme.typography.labelSmall, color = Spartan.TextDim)
        Spacer(Modifier.height(4.dp))
        HudPanel(Modifier.fillMaxWidth(), accent = Spartan.TextDim, contentPadding = 10.dp, cut = 8.dp) {
            BasicTextField(
                model, { model = it }, singleLine = true,
                textStyle = MaterialTheme.typography.labelMedium.copy(color = Spartan.Text),
                cursorBrush = SolidColor(accent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HoloButton("Generate", Modifier.weight(2f), accent = accent, filled = true, enabled = !busy && prompt.isNotBlank()) {
                onGenerate(owner, prompt, provider, model)
            }
            HoloButton("Default prompt", Modifier.weight(2f), accent = Spartan.TextDim) { prompt = defaultPrompt }
        }
    }
}
