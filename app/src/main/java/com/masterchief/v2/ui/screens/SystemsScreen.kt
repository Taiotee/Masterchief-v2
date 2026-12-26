package com.masterchief.v2.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.positionInRoot
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.masterchief.v2.BuildConfig
import com.masterchief.v2.ai.ModelChoice
import com.masterchief.v2.ai.ModelInfo
import com.masterchief.v2.ai.Provider
import com.masterchief.v2.ai.Role
import com.masterchief.v2.data.PortraitOwner
import com.masterchief.v2.data.SpartanSettings
import com.masterchief.v2.ui.ModelListUi
import com.masterchief.v2.ui.components.HoloButton
import com.masterchief.v2.ui.components.HudPanel
import com.masterchief.v2.ui.components.Readout
import com.masterchief.v2.ui.theme.Spartan

@Composable
fun SystemsScreen(
    settings: SpartanSettings,
    models: Map<Provider, ModelListUi>,
    overlayGranted: Boolean,
    batteryExempt: Boolean,
    onSaveKey: (Provider, String) -> Unit,
    onFetch: (Provider) -> Unit,
    onChoose: (Role, ModelChoice?) -> Unit,
    onSounds: (Boolean) -> Unit,
    onBoot: (Boolean) -> Unit,
    onOverlay: (Boolean) -> Unit,
    onBatteryExempt: () -> Unit,
    portraitStatus: Map<PortraitOwner, String?> = emptyMap(),
    onGeneratePortrait: (PortraitOwner, String, Provider, String) -> Unit = { _, _, _, _ -> },
    onGalleryPortrait: (PortraitOwner, android.net.Uri) -> Unit = { _, _ -> },
    onResetPortrait: (PortraitOwner) -> Unit = {},
    cropping: Pair<PortraitOwner, android.graphics.Bitmap>? = null,
    onCropSave: (Int, Int, Int) -> Unit = { _, _, _ -> },
    onCropCancel: () -> Unit = {},
    voicePanel: @Composable () -> Unit = {},
    onAskCortana: (String) -> Unit = {},
) {
    var picking by remember { mutableStateOf<Role?>(null) }

    // ---------------- pages: the main page (quick switches + groups) or one group's page
    var group by rememberSaveable { mutableStateOf<SysGroup?>(null) }
    val scroll = remember(group) { androidx.compose.foundation.ScrollState(0) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val anchors = remember { androidx.compose.runtime.mutableStateMapOf<SysPanel, Int>() }
    var flash by remember { mutableStateOf<SysPanel?>(null) }
    var pendingJump by remember { mutableStateOf<SysPanel?>(null) }

    if (cropping != null) {
        CropScreen(cropping.first, cropping.second, onCropSave, onCropCancel)
        return
    }

    val role = picking
    androidx.compose.runtime.SideEffect { SettingsJump.showing = if (role != null) com.masterchief.v2.local.Pages.PICKER else group?.name ?: com.masterchief.v2.local.Pages.MAIN }
    if (role != null) {
        BackHandler { picking = null }
        ModelPicker(
            role = role,
            settings = settings,
            models = models,
            onFetch = onFetch,
            onPick = { onChoose(role, it); picking = null },
            onDismiss = { picking = null },
        )
        return
    }


    if (group != null) BackHandler { group = null }
    val updatesY = remember { floatArrayOf(0f) }

    // ---------------- search: jump to any setting, or hand the question to Cortana
    var query by rememberSaveable { mutableStateOf("") }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val results = remember(query) { SystemsIndex.search(query) }
    androidx.compose.runtime.LaunchedEffect(flash) { if (flash != null) { kotlinx.coroutines.delay(1800); flash = null } }
    fun jump(p: SysPanel) {
        keyboard?.hide(); query = ""
        com.masterchief.v2.SpartanApp.instance.sounds.play(com.masterchief.v2.sound.Sfx.SCAN, 0.5f)
        group = p.group
        pendingJump = p
    }
    // Scroll to the panel once its page has been laid out, then outline it.
    androidx.compose.runtime.LaunchedEffect(pendingJump, group, pendingJump?.let { anchors[it] }) {
        val p = pendingJump ?: return@LaunchedEffect
        if (group != p.group) return@LaunchedEffect
        var y = anchors[p] ?: return@LaunchedEffect
        kotlinx.coroutines.delay(120)
        if (p == SysPanel.UPDATES && SettingsJump.toSkills) y += (SettingsJump.skillsY - updatesY[0]).toInt().coerceAtLeast(0)
        SettingsJump.toSkills = false
        scroll.animateScrollTo((y - 24).coerceAtLeast(0))
        flash = p
        pendingJump = null
    }
    fun ask(q: String) { keyboard?.hide(); query = ""; onAskCortana("Find this for me: $q") }
    // Cortana's "Open … settings" button.
    val jumpTo by SettingsJump.request.collectAsState()
    androidx.compose.runtime.LaunchedEffect(jumpTo) {
        val p = jumpTo ?: return@LaunchedEffect
        jump(p)
        SettingsJump.done()
    }
    @Composable
    fun Anchor(p: SysPanel, content: @Composable () -> Unit) {
        // a Column, not a Box: some of these are more than one panel, and a Box would draw them on top of each other
        Column(
            Modifier.fillMaxWidth()
                .onGloballyPositioned { anchors[p] = it.positionInParent().y.toInt(); if (p == SysPanel.UPDATES) updatesY[0] = it.positionInRoot().y }
                .then(if (flash == p) Modifier.border(2.dp, Spartan.Holo) else Modifier)
        ) { content() }
    }

    @Composable
    fun Panel(p: SysPanel) {
        when (p) {
            SysPanel.PROVIDERS -> {
                HudPanel(title = "AI Providers", accent = Spartan.HoloViolet) {
                    ProviderRow(Provider.OPENROUTER, settings.openRouterKey, "OpenRouter API key (sk-or-…)", true, models, onSaveKey, onFetch)
                    Spacer(Modifier.height(14.dp))
                    ProviderRow(Provider.GEMINI, settings.geminiKey, "Gemini API key (from Google AI Studio)", true, models, onSaveKey, onFetch)
                    Spacer(Modifier.height(14.dp))
                    ProviderRow(Provider.LOCAL, settings.localServerUrl, "Server address, e.g. 192.168.1.20:11434", false, models, onSaveKey, onFetch)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Local AI: run Ollama or LM Studio on a computer on your Wi-Fi and enter its address. On-phone models arrive in a later update.",
                        style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
                    )
                }

            }
            SysPanel.CORE -> {
                HudPanel(title = "AI Core — model per role", accent = Spartan.Holo) {
                    Role.entries.forEach { r ->
                        val c = settings.choices[r]
                        Column(
                            Modifier.fillMaxWidth().clickable { picking = r }.padding(vertical = 8.dp)
                        ) {
                            Text(r.label.uppercase(), style = MaterialTheme.typography.titleSmall, color = Spartan.Holo)
                            Text(r.description, style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
                            Text(
                                c?.let { "▸ ${it.provider.label} · ${it.label}" } ?: "▸ No model assigned",
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (c == null) Spartan.Visorgold else Spartan.Text
                            )
                            Spacer(Modifier.height(8.dp))
                            HoloButton(
                                if (c == null) "Choose model" else "Change model",
                                Modifier.fillMaxWidth(),
                                accent = if (c == null) Spartan.Visorgold else Spartan.Holo,
                                filled = c == null,
                            ) { picking = r }
                        }
                    }
                }

            }
            SysPanel.CONNECTIONS -> ConnectionsPanel()
            SysPanel.LOCAL -> OfflinePanel()
            SysPanel.MEMORY -> MemoryPanel()
            SysPanel.PHONE -> PhoneAccessPanel()
            SysPanel.DOCS -> DocumentsPanel()
            SysPanel.CLEAN -> SmartCleanPanel()
            SysPanel.AUTO -> AutomationsPanel()
            SysPanel.NOTIFY -> NotificationsPanel()
            SysPanel.RESTART -> RestartPanel()
            SysPanel.FINANCE -> FinancePanel()
            SysPanel.EXTRAS -> ExtrasPanel()
            SysPanel.UPDATES -> UpdatesPanel()
            SysPanel.EMAIL -> EmailPanel(settings)
            SysPanel.SECURITY -> SecurityPanel(settings.security)
            SysPanel.VOICE -> voicePanel()
            SysPanel.BACKDROPS -> BackdropPanel()
            SysPanel.PORTRAITS -> PortraitStudio(settings, portraitStatus, onGeneratePortrait, onGalleryPortrait, onResetPortrait)
            SysPanel.INTERFACE -> {
                HudPanel(title = "Floating icons & start-up", accent = Spartan.Armor) {
                    ToggleRow("Floating icons", "Over every app. Drag an icon onto ✕ to close" + if (!overlayGranted) " (needs permission)" else "", settings.overlayOn && overlayGranted, onOverlay)
                    ToggleRow("Boot sequence", "Animated start-up", settings.bootAnimationOn, onBoot)
                }
            }
            SysPanel.SOUND -> {
                HudPanel(title = "Sound effects & music", accent = Spartan.Armor) {
                    ToggleRow("Sound effects", "Futuristic interface sounds", settings.soundsOn, onSounds)
                    if (settings.soundsOn) {
                        val bctx = androidx.compose.ui.platform.LocalContext.current
                        var bootMode by remember { mutableStateOf(com.masterchief.v2.sound.BootMusic.mode(bctx)) }
                        var trackName by remember { mutableStateOf(com.masterchief.v2.sound.BootMusic.trackName(bctx)) }
                        val pick = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
                            if (uri != null && com.masterchief.v2.sound.BootMusic.setTrack(bctx, uri)) {
                                bootMode = com.masterchief.v2.sound.BootMusic.Mode.CUSTOM
                                trackName = com.masterchief.v2.sound.BootMusic.trackName(bctx)
                                com.masterchief.v2.sound.BootMusic.play(bctx)
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text("BOOT MUSIC", style = MaterialTheme.typography.labelMedium, color = Spartan.Text)
                        Text(
                            if (bootMode == com.masterchief.v2.sound.BootMusic.Mode.CUSTOM && trackName.isNotBlank()) "Playing the opening of “$trackName” at start-up."
                            else "Spartan theme: an original choir-and-drums cue timed to the boot sequence. Or pick any song on your phone.",
                            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
                        )
                        Spacer(Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            com.masterchief.v2.sound.BootMusic.Mode.entries.forEach { m ->
                                HoloButton(m.label, Modifier.weight(1f), accent = Spartan.Armor, filled = bootMode == m) {
                                    if (m == com.masterchief.v2.sound.BootMusic.Mode.CUSTOM && !com.masterchief.v2.sound.BootMusic.hasTrack(bctx)) {
                                        pick.launch(arrayOf("audio/*"))
                                    } else {
                                        bootMode = m
                                        com.masterchief.v2.sound.BootMusic.setMode(bctx, m)
                                        com.masterchief.v2.sound.BootMusic.play(bctx)
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            HoloButton("▶ Preview", Modifier.weight(1f), accent = Spartan.Armor) { com.masterchief.v2.sound.BootMusic.play(bctx) }
                            HoloButton("Choose a song…", Modifier.weight(1f), accent = Spartan.Armor) { pick.launch(arrayOf("audio/*")) }
                            HoloButton("■", accent = Spartan.TextDim) { com.masterchief.v2.sound.BootMusic.stop() }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text("THEME TONES — tap to hear", style = MaterialTheme.typography.labelMedium, color = Spartan.Text)
                        Spacer(Modifier.height(4.dp))
                        val tones = listOf(
                            "Done" to com.masterchief.v2.sound.Sfx.DONE, "Sent" to com.masterchief.v2.sound.Sfx.SENT,
                            "Approve?" to com.masterchief.v2.sound.Sfx.APPROVE, "Nudge" to com.masterchief.v2.sound.Sfx.NUDGE,
                            "Reminder" to com.masterchief.v2.sound.Sfx.REMINDER, "Briefing" to com.masterchief.v2.sound.Sfx.BRIEFING,
                            "Mission" to com.masterchief.v2.sound.Sfx.MISSION_START, "Complete" to com.masterchief.v2.sound.Sfx.MISSION_DONE,
                            "Clean-up" to com.masterchief.v2.sound.Sfx.CLEAN, "Interrupt" to com.masterchief.v2.sound.Sfx.INTERRUPT,
                            "Wake" to com.masterchief.v2.sound.Sfx.WAKE, "Standby" to com.masterchief.v2.sound.Sfx.SESSION_END,
                            "Market ▲" to com.masterchief.v2.sound.Sfx.MARKET_UP, "Market ▼" to com.masterchief.v2.sound.Sfx.MARKET_DOWN,
                            "Alert" to com.masterchief.v2.sound.Sfx.REMINDER,
                        )
                        tones.chunked(3).forEach { row ->
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                row.forEach { (label, sfx) ->
                                    HoloButton(label, Modifier.weight(1f), accent = Spartan.Armor) { com.masterchief.v2.SpartanApp.instance.sounds.play(sfx, 0.8f) }
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                        }
                    }
                }
            }
            SysPanel.BACKGROUND -> {
                HudPanel(title = "Run in background", accent = Spartan.Armor) {
                    Readout("Background protection", if (batteryExempt) "ACTIVE" else "OFF", valueColor = if (batteryExempt) Spartan.Ok else Spartan.Visorgold)
                    if (!batteryExempt) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "ColorOS closes background apps. Allow Spartan OS to run unrestricted so the floating icons stay alive.",
                            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
                        )
                        Spacer(Modifier.height(8.dp))
                        HoloButton("Allow background", Modifier.fillMaxWidth(), accent = Spartan.Armor, onClick = onBatteryExempt)
                    }
                }
            }
            SysPanel.ABOUT -> {
                HudPanel(title = "About", accent = Spartan.TextDim) {
                    Readout("Build", "v${BuildConfig.VERSION_NAME}")
                    Readout("Device profile", "OPPO A74 5G · Android 13")
                    Readout("Phase", "9 of 9 — complete")
                }
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp)) {
        val g = group
        if (g == null) {
            Text("SYSTEMS", style = MaterialTheme.typography.headlineMedium, color = Spartan.Text)
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "‹ SYSTEMS", style = MaterialTheme.typography.titleSmall, color = Spartan.Holo,
                    modifier = Modifier.clickable { group = null }.padding(end = 12.dp, top = 8.dp, bottom = 8.dp),
                )
            }
            Text(g.title.uppercase(), style = MaterialTheme.typography.headlineMedium, color = Spartan.Text)
        }
        Spacer(Modifier.height(8.dp))
        SystemsSearchBar(query, { query = it }, focus) {
            results.firstOrNull()?.let { jump(it.panel) } ?: if (query.isNotBlank()) ask(query) else Unit
        }
    }
    Box(Modifier.fillMaxWidth().weight(1f)) {
    Column(
        Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        val g = group
        if (g == null) {
            QuickSwitches(
                settings = settings,
                overlayGranted = overlayGranted,
                onOverlay = onOverlay,
                onSounds = onSounds,
                onModel = { picking = Role.CORTANA },
            )
            GroupList("SETTINGS", SysGroup.entries.filter { !it.more }) { group = it }
            GroupList("MORE", SysGroup.entries.filter { it.more }) { group = it }
        } else {
            g.panels.forEach { p -> Anchor(p) { Panel(p) } }
        }
        Spacer(Modifier.height(8.dp))
    }
    if (query.isNotBlank()) Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        SystemsSearchResults(query, results, onPick = { jump(it.panel) }, onAsk = { ask(it) })
    }
    }
    }

}

@Composable
private fun ProviderRow(
    provider: Provider,
    saved: String,
    hint: String,
    secret: Boolean,
    models: Map<Provider, ModelListUi>,
    onSave: (Provider, String) -> Unit,
    onFetch: (Provider) -> Unit,
) {
    var text by rememberSaveable(provider) { mutableStateOf("") }
    val state = models[provider] ?: ModelListUi()
    val switches by com.masterchief.v2.ai.ApiSwitch.state.collectAsState()
    val switchedOff = switches[com.masterchief.v2.ai.ApiSwitch.forProvider(provider)] == false
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(provider.label.uppercase(), style = MaterialTheme.typography.titleSmall, color = Spartan.Text)
        Spacer(Modifier.weight(1f))
        Text(
            when {
                switchedOff -> "SWITCHED OFF"
                saved.isBlank() -> "NOT LINKED"
                secret -> "LINKED ••••${saved.takeLast(4)}"
                else -> "LINKED"
            },
            style = MaterialTheme.typography.labelSmall,
            color = if (saved.isBlank() || switchedOff) Spartan.Visorgold else Spartan.Ok
        )
    }
    Spacer(Modifier.height(6.dp))
    Field(text, { text = it }, if (!secret && saved.isNotBlank()) saved else hint, secret)
    Spacer(Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        HoloButton("Save", Modifier.weight(1f), enabled = text.isNotBlank()) { onSave(provider, text); text = "" }
        HoloButton("Get models", Modifier.weight(1f), accent = Spartan.HoloViolet, enabled = saved.isNotBlank() && !state.loading) { onFetch(provider) }
    }
    val status = when {
        state.loading -> "Scanning model list…"
        state.error != null -> "⚠ ${state.error}"
        state.models.isNotEmpty() -> "${state.models.size} models available — assign them under AI CORE below"
        else -> null
    }
    if (status != null) {
        Spacer(Modifier.height(4.dp))
        Text(status, style = MaterialTheme.typography.labelMedium, color = if (state.error != null) Spartan.Danger else Spartan.TextDim)
    }
}

@Composable
private fun Field(value: String, onChange: (String) -> Unit, hint: String, secret: Boolean) {
    HudPanel(Modifier.fillMaxWidth(), accent = Spartan.TextDim, contentPadding = 10.dp, cut = 8.dp) {
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = MaterialTheme.typography.labelMedium.copy(color = Spartan.Text),
            cursorBrush = SolidColor(Spartan.Holo),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            modifier = Modifier.fillMaxWidth(),
            decorationBox = { inner ->
                if (value.isEmpty()) Text(hint, style = MaterialTheme.typography.labelMedium, color = Spartan.TextDim)
                inner()
            }
        )
    }
}

@Composable
private fun ToggleRow(title: String, sub: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title.uppercase(), style = MaterialTheme.typography.titleSmall, color = Spartan.Text)
            Text(sub, style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
        }
        Switch(
            checked = checked, onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Spartan.Void, checkedTrackColor = Spartan.Armor,
                uncheckedThumbColor = Spartan.TextDim, uncheckedTrackColor = Spartan.Panel,
                uncheckedBorderColor = Spartan.TextDim,
            )
        )
    }
}

@Composable
private fun ModelPicker(
    role: Role,
    settings: SpartanSettings,
    models: Map<Provider, ModelListUi>,
    onFetch: (Provider) -> Unit,
    onPick: (ModelChoice?) -> Unit,
    onDismiss: () -> Unit,
) {
    val linked = Provider.entries.filter { settings.isConfigured(it) }
    var provider by remember { mutableStateOf(settings.choices[role]?.provider?.takeIf { it in linked } ?: linked.firstOrNull()) }
    var query by remember { mutableStateOf("") }
    var freeOnly by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("SELECT MODEL", style = MaterialTheme.typography.titleLarge, color = Spartan.Holo)
                Text(role.label, style = MaterialTheme.typography.labelMedium, color = Spartan.TextDim)
            }
            HoloButton("Close", accent = Spartan.TextDim, onClick = onDismiss)
        }
        Spacer(Modifier.height(12.dp))
        if (linked.isEmpty()) {
            Text("Link a provider first: add an OpenRouter or Gemini key, or a local server address.", style = MaterialTheme.typography.bodyLarge, color = Spartan.Visorgold)
            return@Column
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            linked.forEach { p ->
                HoloButton(
                    p.label.substringBefore(" ").let { if (p == Provider.GEMINI) "Gemini" else it },
                    Modifier.weight(1f),
                    accent = if (p == provider) Spartan.Holo else Spartan.TextDim,
                    filled = p == provider,
                ) {
                    provider = p
                    if (models[p]?.models.isNullOrEmpty()) onFetch(p)
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Field(query, { query = it }, "Search models…", false)
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (provider == Provider.OPENROUTER) {
                Text("FREE ONLY", style = MaterialTheme.typography.labelMedium, color = Spartan.TextDim)
                Spacer(Modifier.width(8.dp))
                Switch(freeOnly, { freeOnly = it }, colors = SwitchDefaults.colors(checkedTrackColor = Spartan.Ok))
            }
            Spacer(Modifier.weight(1f))
            HoloButton("Unassign", accent = Spartan.Danger) { onPick(null) }
        }
        Spacer(Modifier.height(8.dp))
        val p = provider
        val state = p?.let { models[it] } ?: ModelListUi()
        when {
            p == null -> Unit
            state.loading -> Text("Scanning ${p.label}…", style = MaterialTheme.typography.labelMedium, color = Spartan.Holo)
            state.error != null -> Text("⚠ ${state.error}", style = MaterialTheme.typography.bodyMedium, color = Spartan.Danger)
            state.models.isEmpty() -> HoloButton("Get ${p.label} models", Modifier.fillMaxWidth()) { onFetch(p) }
            else -> {
                val q = query.trim().lowercase()
                val filtered = state.models.filter {
                    (q.isEmpty() || it.name.lowercase().contains(q) || it.id.lowercase().contains(q)) &&
                        (!freeOnly || it.isFree)
                }
                Text("${filtered.size} MODELS", style = MaterialTheme.typography.labelSmall, color = Spartan.TextDim)
                Spacer(Modifier.height(6.dp))
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(filtered, key = { it.id }) { m ->
                        ModelRow(m, selected = settings.choices[role]?.let { it.provider == m.provider && it.modelId == m.id } == true) {
                            onPick(m.toChoice())
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelRow(m: ModelInfo, selected: Boolean, onClick: () -> Unit) {
    val accent = if (selected) Spartan.Visorgold else Spartan.Holo
    Box(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        HudPanel(Modifier.fillMaxWidth(), accent = accent, contentPadding = 10.dp, cut = 8.dp) {
            Text(m.name, style = MaterialTheme.typography.bodyLarge, color = Spartan.Text)
            Text(m.id, style = MaterialTheme.typography.labelSmall, color = Spartan.TextDim)
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                m.contextLength?.let { Tag("${it / 1000}K CTX", Spartan.TextDim) }
                if (m.isFree) Tag("FREE", Spartan.Ok)
                else if (m.promptPricePerM != null) Tag("$" + "%.2f".format(m.promptPricePerM) + "/M IN", Spartan.Visorgold)
                if (m.vision) Tag("VISION", Spartan.HoloViolet)
                if (selected) Tag("ACTIVE", Spartan.Visorgold)
            }
        }
    }
}

@Composable
private fun Tag(text: String, color: Color) {
    Text(text, style = MaterialTheme.typography.labelSmall, color = color)
}


/** The main page's top: the switches people change most, one tap each. */
@Composable
private fun QuickSwitches(
    settings: SpartanSettings,
    overlayGranted: Boolean,
    onOverlay: (Boolean) -> Unit,
    onSounds: (Boolean) -> Unit,
    onModel: () -> Unit,
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val switches by com.masterchief.v2.ai.ApiSwitch.state.collectAsState()
    var nudges by remember { mutableStateOf(com.masterchief.v2.auto.Proactive.enabled(ctx)) }
    fun set(key: String, on: Boolean) {
        scope.launch { com.masterchief.v2.ai.SettingsControl.find(key)?.write?.invoke(ctx.applicationContext, if (on) "on" else "off") }
    }
    HudPanel(title = "Quick switches", accent = Spartan.Holo) {
        ToggleRow("Speak replies", "Cortana and Chief answer out loud", settings.voice.speakReplies) { set("speak_replies", it) }
        ToggleRow("Floating icons", "Cortana and Chief over every app" + if (!overlayGranted) " (needs permission)" else "",
            settings.overlayOn && overlayGranted, onOverlay)
        ToggleRow("Proactive nudges", "Cortana speaks up when something needs you", nudges) { nudges = it; set("proactive_nudges", it) }
        ToggleRow("Web search", "Online answers and current information",
            switches[com.masterchief.v2.ai.ApiSwitch.Api.WEB] != false) { set("web_search", it) }
        ToggleRow("Sound effects", "Interface sounds and tones", settings.soundsOn, onSounds)
        Spacer(Modifier.height(4.dp))
        val c = settings.choices[Role.CORTANA]
        Column(Modifier.fillMaxWidth().clickable(onClick = onModel).padding(vertical = 8.dp)) {
            Text("CORTANA'S MODEL", style = MaterialTheme.typography.labelMedium, color = Spartan.Text)
            Text(c?.let { "${it.provider.label} · ${it.label}  ›" } ?: "None chosen — tap to choose  ›",
                style = MaterialTheme.typography.bodyMedium, color = if (c == null) Spartan.Visorgold else Spartan.Holo)
        }
    }
}

/** One tappable row per group; each opens that group's page. */
@Composable
private fun GroupList(title: String, groups: List<SysGroup>, onOpen: (SysGroup) -> Unit) {
    HudPanel(title = title.lowercase().replaceFirstChar { it.uppercase() }, accent = if (title == "MORE") Spartan.TextDim else Spartan.Visorgold) {
        groups.forEachIndexed { i, g ->
            if (i > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(Spartan.TextDim.copy(alpha = 0.2f)))
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable { onOpen(g) }.padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(g.title, style = MaterialTheme.typography.titleSmall, color = Spartan.Text)
                    Text(g.subtitle, style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
                }
                Text("›", style = MaterialTheme.typography.titleLarge, color = Spartan.Holo, modifier = Modifier.padding(start = 12.dp))
            }
        }
    }
}
