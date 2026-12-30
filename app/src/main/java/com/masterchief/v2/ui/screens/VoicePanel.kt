package com.masterchief.v2.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.masterchief.v2.conversation.Persona
import com.masterchief.v2.data.VoiceSettings
import com.masterchief.v2.ui.components.HoloButton
import com.masterchief.v2.ui.components.HudPanel
import com.masterchief.v2.ui.components.Readout
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.launch
import com.masterchief.v2.ui.components.SegmentBar
import com.masterchief.v2.ui.theme.Spartan
import com.masterchief.v2.voice.WakeWord

@Composable
fun VoicePanel(
    voice: VoiceSettings,
    voices: List<Pair<String, String>>,
    wakeModel: WakeWord.ModelState,
    micGranted: Boolean,
    onChange: (VoiceSettings) -> Unit,
    onTest: (Persona) -> Unit,
    onDownloadWake: () -> Unit,
    onWakeToggle: (Boolean) -> Unit,
) {
    HudPanel(title = "Voice", accent = Spartan.Holo) {
        Toggle("Speak replies", "Cortana and Chief answer out loud in chat", voice.speakReplies) { onChange(voice.copy(speakReplies = it)) }
        Toggle("Confirm hands-free", "Wake word: shows what it heard for 2 seconds at the start of a conversation — tap the caption to cancel", voice.confirmHandsFree) { onChange(voice.copy(confirmHandsFree = it)) }
        EngineChoice(voice, onChange)
        MicChoice(voice, onChange)
        if (voice.liveVoice) {
            LiveCheck()
            LiveVoices(voice, onChange)
        }
        Toggle(
            "Natural conversation",
            "Standard engine: one microphone stays open the whole time: talk over Cortana or Chief and they stop at once, " +
                "and nothing you say right after is cut off. Your words go to the phone's own recogniser (or Gemini as backup). " +
                "Off = the phone's recogniser listens by itself, as before.",
            voice.naturalListening
        ) { onChange(voice.copy(naturalListening = it)) }
        HearingTest()
        Toggle("Talk over to interrupt", "Speak while Cortana or Chief is talking and they stop and listen — for corrections. (Or tap Mic.) Needs the wake word engine.", voice.bargeIn) { onChange(voice.copy(bargeIn = it)) }
        Spacer(Modifier.height(4.dp))
        Text("KEEP LISTENING AFTER A REPLY", style = MaterialTheme.typography.labelMedium, color = Spartan.Text)
        Text(
            "One “Cortana” starts a conversation: after each reply she keeps listening for a follow-up without the wake word, " +
                "until you're quiet this long (or say “that's all” / “thanks”).",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(0 to "Off", 8 to "8 s", 15 to "15 s", 30 to "30 s").forEach { (sec, label) ->
                HoloButton(label, Modifier.weight(1f), filled = voice.followUpSeconds == sec) { onChange(voice.copy(followUpSeconds = sec)) }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text("CHARACTER EFFECTS", style = MaterialTheme.typography.labelMedium, color = Spartan.Text)
        Text(
            "Subtle keeps the voices natural with a hint of hologram (Cortana) and helmet (Chief). Full is the heavy sci-fi radio sound.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
        Spacer(Modifier.height(4.dp))
        val level = if (!voice.effects) 0 else voice.fxLevel
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(0 to "Off", 1 to "Subtle", 2 to "Full").forEach { (l, label) ->
                HoloButton(label, Modifier.weight(1f), filled = level == l) { onChange(voice.copy(effects = l > 0, fxLevel = if (l == 0) voice.fxLevel else l)) }
            }
        }

        Spacer(Modifier.height(10.dp))
        Text("WAKE WORD", style = MaterialTheme.typography.titleSmall, color = Spartan.Holo)
        Text(
            "Say “Cortana” or “Chief” from any screen, even with the phone locked. Runs offline on the phone. " +
                "Long-press a floating icon to talk without the wake word.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
        Spacer(Modifier.height(6.dp))
        when (wakeModel) {
            WakeWord.ModelState.Ready -> {
                Toggle("Wake word", if (micGranted) "Listening engine installed" else "Needs microphone permission", voice.wakeWord && micGranted, onWakeToggle)
                if (voice.wakeWord) {
                    val st by WakeWord.status.collectAsState()
                    val heard by WakeWord.lastHeard.collectAsState()
                    val paused by com.masterchief.v2.voice.Listening.pausedUntil.collectAsState()
                    val isPaused = paused > System.currentTimeMillis()
                    Readout("Status", if (isPaused) "PAUSED UNTIL " + com.masterchief.v2.voice.Listening.untilText() else st.uppercase())
                    val all by com.masterchief.v2.SpartanApp.instance.settings.settings.collectAsState(initial = com.masterchief.v2.data.SpartanSettings())
                    val vp by com.masterchief.v2.voice.VoicePrint.print.collectAsState()
                    val vctx = androidx.compose.ui.platform.LocalContext.current
                    val vscope = androidx.compose.runtime.rememberCoroutineScope()
                    androidx.compose.runtime.LaunchedEffect(Unit) { com.masterchief.v2.voice.VoicePrint.refresh(vctx) }
                    Toggle(
                        "Answer only my voice",
                        if (vp == null) "Record your voice first: Systems → Security & privacy → Record my voice"
                        else "Voice matching — or say “Cortana, turn off voice matching” / “turn on voice matching”",
                        all.security.voiceLock && vp != null,
                    ) { on ->
                        vscope.launch {
                            val msg = com.masterchief.v2.voice.Listening.setVoiceMatch(vctx.applicationContext, on)
                            android.widget.Toast.makeText(vctx, msg, android.widget.Toast.LENGTH_LONG).show()
                        }
                    }
                    Toggle(
                        "New wake listener (trial)",
                        "Checks first whether a sound could be a name at all, and only then runs the full speech check. Should wake less by mistake and use less battery. " +
                            "Off = the listener you've always had.",
                        voice.wakeTrial
                    ) { onChange(voice.copy(wakeTrial = it)) }
                    if (voice.wakeTrial) {
                        val measured by androidx.compose.runtime.produceState(WakeWord.trialText()) { while (true) { value = WakeWord.trialText(); kotlinx.coroutines.delay(5_000) } }
                        measured?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim) }
                    }
                    Text(if (heard.isNotBlank()) "Last heard: $heard" else "Tip: say “Cortana” (or “Chief”) on its own, then pause for the chime.",
                        style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
                    val blocked by WakeWord.silenced.collectAsState()
                    if (blocked) {
                        val rctx = androidx.compose.ui.platform.LocalContext.current
                        Spacer(Modifier.height(6.dp))
                        HoloButton("Re-arm the microphone", Modifier.fillMaxWidth(), accent = Spartan.Danger) {
                            com.masterchief.v2.overlay.FloatingBubbleService.rearm(rctx.applicationContext)
                        }
                    }
                    if (isPaused) {
                        val ctx = androidx.compose.ui.platform.LocalContext.current
                        val sc = androidx.compose.runtime.rememberCoroutineScope()
                        Spacer(Modifier.height(6.dp))
                        HoloButton("Resume listening now", Modifier.fillMaxWidth()) {
                            sc.launch { com.masterchief.v2.voice.Listening.start(ctx.applicationContext) }
                        }
                    }
                }
            }
            is WakeWord.ModelState.Downloading -> {
                Readout("Downloading engine", "${(wakeModel.progress * 100).toInt()}%")
                Spacer(Modifier.height(6.dp))
                SegmentBar(wakeModel.progress, Modifier.fillMaxWidth(), Spartan.Holo)
            }
            is WakeWord.ModelState.Failed -> {
                Text("⚠ ${wakeModel.reason}", style = MaterialTheme.typography.labelMedium, color = Spartan.Danger)
                Spacer(Modifier.height(6.dp))
                HoloButton("Retry download (40 MB)", Modifier.fillMaxWidth(), onClick = onDownloadWake)
            }
            WakeWord.ModelState.Missing -> {
                HoloButton("Install wake word engine (40 MB)", Modifier.fillMaxWidth(), filled = true, onClick = onDownloadWake)
            }
        }

        Spacer(Modifier.height(14.dp))
        Text("VOICE ENGINE", style = MaterialTheme.typography.titleSmall, color = Spartan.Holo)
        val hasGemini by androidx.compose.runtime.produceState(false) {
            value = runCatching { com.masterchief.v2.SpartanApp.instance.settings.current().geminiKey.isNotBlank() }.getOrDefault(false)
        }
        Text(
            if (hasGemini) "Natural uses Google's neural voices through your Gemini key: real intonation and expression, like a person talking. " +
                "It needs internet and costs roughly 1–2 cents per minute of speech; offline or at a limit it switches to the phone voice by itself."
            else "Natural voices need a Gemini API key (Systems → AI & memory → AI Core). Until then the improved phone voice is used.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            HoloButton("Natural", Modifier.weight(1f), filled = voice.engine == "natural", enabled = hasGemini) { onChange(voice.copy(engine = "natural")) }
            HoloButton("Phone voice", Modifier.weight(1f), filled = voice.engine != "natural" || !hasGemini) { onChange(voice.copy(engine = "phone")) }
        }
        com.masterchief.v2.voice.NeuralVoice.lastError.takeIf { it.isNotBlank() && voice.engine == "natural" }?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = Spartan.Visorgold)
        }
        if (voice.engine == "natural" && hasGemini) {
            Spacer(Modifier.height(10.dp))
            NeuralPicker("Cortana", Spartan.Holo, voice.cortanaNeural, { onChange(voice.copy(cortanaNeural = it)) }) { onTest(Persona.CORTANA) }
            Spacer(Modifier.height(10.dp))
            NeuralPicker("Master Chief", Spartan.Armor, voice.chiefNeural, { onChange(voice.copy(chiefNeural = it)) }) { onTest(Persona.CHIEF) }
            Spacer(Modifier.height(10.dp))
            Text("PHONE VOICE (used offline)", style = MaterialTheme.typography.labelMedium, color = Spartan.TextDim)
        }
        Spacer(Modifier.height(8.dp))
        CharacterVoice(
            "Cortana", Spartan.Holo, voice.cortanaVoice, voice.cortanaPitch, voice.cortanaRate, voices,
            onVoice = { onChange(voice.copy(cortanaVoice = it)) },
            onPitch = { onChange(voice.copy(cortanaPitch = it)) },
            onRate = { onChange(voice.copy(cortanaRate = it)) },
            onTest = { onTest(Persona.CORTANA) },
        )
        Spacer(Modifier.height(14.dp))
        CharacterVoice(
            "Master Chief", Spartan.Armor, voice.chiefVoice, voice.chiefPitch, voice.chiefRate, voices,
            onVoice = { onChange(voice.copy(chiefVoice = it)) },
            onPitch = { onChange(voice.copy(chiefPitch = it)) },
            onRate = { onChange(voice.copy(chiefRate = it)) },
            onTest = { onTest(Persona.CHIEF) },
        )
        Spacer(Modifier.height(10.dp))
        HoloButton("Reset voices to default", Modifier.fillMaxWidth(), accent = Spartan.TextDim) {
            val d = VoiceSettings()
            onChange(voice.copy(cortanaVoice = "", chiefVoice = "", cortanaPitch = d.cortanaPitch, cortanaRate = d.cortanaRate, chiefPitch = d.chiefPitch, chiefRate = d.chiefRate))
        }
    }
}

@Composable
private fun CharacterVoice(
    name: String,
    accent: Color,
    selected: String,
    pitch: Float,
    rate: Float,
    voices: List<Pair<String, String>>,
    onVoice: (String) -> Unit,
    onPitch: (Float) -> Unit,
    onRate: (Float) -> Unit,
    onTest: () -> Unit,
) {
    var open by rememberSaveable(name) { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(name.uppercase(), style = MaterialTheme.typography.titleSmall, color = accent, modifier = Modifier.weight(1f))
        HoloButton("Test", accent = accent, onClick = onTest)
    }
    Spacer(Modifier.height(4.dp))
    val label = voices.firstOrNull { it.first == selected }?.second ?: if (selected.isBlank()) "Automatic" else selected
    Text(
        "Voice: $label  ${if (open) "▲" else "▼"}",
        style = MaterialTheme.typography.bodyMedium, color = Spartan.Text,
        modifier = Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 6.dp)
    )
    if (open) {
        Column(Modifier.fillMaxWidth().padding(start = 8.dp)) {
            VoiceOption("Automatic", selected.isBlank(), accent) { onVoice(""); open = false }
            if (voices.isEmpty()) {
                Text("No voices found. Install Google Speech Services from the Play Store.", style = MaterialTheme.typography.bodySmall, color = Spartan.Visorgold)
            }
            voices.forEach { (id, text) -> VoiceOption(text, id == selected, accent) { onVoice(id); open = false } }
        }
    }
    LabeledSlider("Pitch", pitch, 0.5f..1.6f, accent, onPitch)
    LabeledSlider("Speed", rate, 0.6f..1.5f, accent, onRate)
}

@Composable
private fun VoiceOption(text: String, selected: Boolean, accent: Color, onClick: () -> Unit) {
    Text(
        (if (selected) "■ " else "□ ") + text,
        style = MaterialTheme.typography.labelMedium,
        color = if (selected) accent else Spartan.TextDim,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 6.dp)
    )
}

@Composable
private fun LabeledSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, accent: Color, onChange: (Float) -> Unit) {
    var local by rememberSaveable(label, value) { mutableStateOf(value) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label.uppercase(), style = MaterialTheme.typography.labelMedium, color = Spartan.TextDim, modifier = Modifier.width(64.dp))
        Slider(
            value = local, onValueChange = { local = it }, onValueChangeFinished = { onChange(local) },
            valueRange = range, modifier = Modifier.weight(1f),
            colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent, inactiveTrackColor = Spartan.Panel),
        )
        Text("%.2f".format(local), style = MaterialTheme.typography.labelMedium, color = Spartan.Text, modifier = Modifier.width(44.dp))
    }
}

@Composable
private fun Toggle(title: String, sub: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Column(Modifier.weight(1f)) {
            Text(title.uppercase(), style = MaterialTheme.typography.titleSmall, color = Spartan.Text)
            Text(sub, style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
        }
        Switch(
            checked = checked, onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Spartan.Void, checkedTrackColor = Spartan.Holo,
                uncheckedThumbColor = Spartan.TextDim, uncheckedTrackColor = Spartan.Panel, uncheckedBorderColor = Spartan.TextDim,
            )
        )
    }
}

@Composable
private fun NeuralPicker(name: String, accent: Color, selected: String, onPick: (String) -> Unit, onTest: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("$name — ${selected}", style = MaterialTheme.typography.titleSmall, color = accent, modifier = Modifier.weight(1f))
        HoloButton("Test", accent = accent, onClick = onTest)
    }
    Spacer(Modifier.height(4.dp))
    com.masterchief.v2.voice.NeuralVoice.voices.chunked(2).forEach { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            row.forEach { (id, feel) ->
                HoloButton("$id · $feel", Modifier.weight(1f), accent = accent, filled = id == selected) { onPick(id) }
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}


/** Records one sentence and shows what each speech engine wrote, plus what was heard last in conversation. */
@Composable
private fun HearingTest() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var status by rememberSaveable { mutableStateOf("") }
    var running by rememberSaveable { mutableStateOf(false) }
    val last by com.masterchief.v2.voice.LiveEar.last.collectAsState()
    if (last.isNotBlank()) Text("Last heard — $last", style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
    Spacer(Modifier.height(4.dp))
    HoloButton(if (running) "Listening… say a sentence" else "Test how well I hear you", Modifier.fillMaxWidth(), enabled = !running) {
        running = true
        status = "Say a normal sentence, then pause."
        scope.launch {
            status = com.masterchief.v2.voice.WakeWord.pausedWhile {
                com.masterchief.v2.voice.LiveEar.hearingTest(context.applicationContext) { status = it }
            }
            running = false
        }
    }
    if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodySmall, color = Spartan.Text)
    Spacer(Modifier.height(4.dp))
}


/** Live conversation: why it last failed, its step-by-step log, and a self-test that checks every step. */
@Composable
private fun LiveCheck() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var report by rememberSaveable { mutableStateOf("") }
    var testing by rememberSaveable { mutableStateOf(false) }
    var showLog by rememberSaveable { mutableStateOf(false) }
    val log by com.masterchief.v2.voice.LiveTalk.log.collectAsState()
    val err = com.masterchief.v2.voice.LiveTalk.lastError
    if (err.isNotBlank()) {
        Text("Live conversation didn't work last time: $err.", style = MaterialTheme.typography.bodySmall, color = Spartan.Visorgold)
    }
    Spacer(Modifier.height(4.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        HoloButton(if (testing) "Testing…" else "Test live conversation", Modifier.weight(1f), enabled = !testing) {
            testing = true
            report = "Checking…"
            scope.launch {
                report = runCatching {
                    com.masterchief.v2.voice.WakeWord.pausedWhile {
                        com.masterchief.v2.voice.LiveTalk.selfTest(context.applicationContext) { report = it }
                    }
                }.getOrElse { "Test failed: ${it.message}" }
                testing = false
            }
        }
        HoloButton(if (showLog) "Hide log" else "Last session log", Modifier.weight(1f), enabled = log.isNotBlank()) { showLog = !showLog }
    }
    if (report.isNotBlank()) Text(report, style = MaterialTheme.typography.bodySmall, color = Spartan.Text)
    if (showLog && log.isNotBlank()) Text(log, style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
    Spacer(Modifier.height(4.dp))
}


/** Live conversation voices: tap a name to hear it in live mode, and that becomes the character's live voice. */
@Composable
private fun LiveVoices(voice: VoiceSettings, onChange: (VoiceSettings) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var open by rememberSaveable { mutableStateOf(false) }
    var msg by rememberSaveable { mutableStateOf("") }
    val cortana = com.masterchief.v2.voice.LiveTalk.liveVoice(Persona.CORTANA, voice)
    val chief = com.masterchief.v2.voice.LiveTalk.liveVoice(Persona.CHIEF, voice)
    HoloButton(if (open) "Hide live voices" else "Live voices — Cortana: $cortana · Chief: $chief", Modifier.fillMaxWidth()) { open = !open }
    if (!open) return
    Text(
        "Live conversation uses Gemini Live's own voices, which can sound different from the natural voices with the same name. " +
            "Tap a name to hear it — the one you tap becomes that character's live voice.",
        style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
    )
    listOf(Persona.CORTANA to Spartan.Holo, Persona.CHIEF to Spartan.Armor).forEach { (p, accent) ->
        val selected = if (p == Persona.CORTANA) cortana else chief
        Spacer(Modifier.height(6.dp))
        Text((if (p == Persona.CORTANA) "CORTANA" else "MASTER CHIEF") + " — $selected", style = MaterialTheme.typography.titleSmall, color = accent)
        Spacer(Modifier.height(4.dp))
        com.masterchief.v2.voice.NeuralVoice.voices.map { it.first }.chunked(4).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { id ->
                    HoloButton(id, Modifier.weight(1f), accent = accent, filled = id == selected) {
                        msg = "Playing $id…"
                        scope.launch {
                            val r = com.masterchief.v2.voice.LiveTalk.preview(context.applicationContext, p, id)
                            if (r.isBlank()) {
                                onChange(if (p == Persona.CORTANA) voice.copy(cortanaLive = id) else voice.copy(chiefLive = id))
                                msg = "$id is now ${if (p == Persona.CORTANA) "Cortana" else "Chief"}'s live voice."
                            } else msg = "$id didn't play, so it wasn't chosen: $r"
                        }
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
    if (msg.isNotBlank()) Text(msg, style = MaterialTheme.typography.bodySmall, color = Spartan.Visorgold)
}


/** Which microphone conversations use, and a test that shows the one really recording. */
@Composable
private fun MicChoice(voice: VoiceSettings, onChange: (VoiceSettings) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val tick = rememberResumeTick()
    val buds = androidx.compose.runtime.remember(tick, voice.mic) { com.masterchief.v2.voice.MicRoute.connected(context) }
    var testing by androidx.compose.runtime.remember { mutableStateOf(false) }
    var report by rememberSaveable { mutableStateOf("") }
    Text("MICROPHONE", style = MaterialTheme.typography.labelMedium, color = Spartan.Text)
    Text(
        "Phone: always the phone's own mic. Bluetooth: your earbuds' mic, best when the phone isn't near you; music sounds worse while you talk. " +
            "Automatic: Bluetooth when it's connected, otherwise the phone. The wake word always uses the phone's mic; you can carry on talking while the earbuds connect.",
        style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
    )
    Spacer(Modifier.height(4.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("phone" to "Phone", "bluetooth" to "Bluetooth", "auto" to "Automatic").forEach { (id, label) ->
            HoloButton(label, Modifier.weight(1f), filled = voice.mic == id) { onChange(voice.copy(mic = id)); report = "" }
        }
    }
    Text(
        if (buds.isEmpty()) "No Bluetooth mic connected. If your earbuds are, switch on Calls for them in the phone's Bluetooth settings."
        else "Bluetooth mic available: " + buds.joinToString(),
        style = MaterialTheme.typography.bodySmall, color = if (buds.isEmpty() && voice.mic == "bluetooth") Spartan.Visorgold else Spartan.TextDim
    )
    Spacer(Modifier.height(4.dp))
    HoloButton(if (testing) "Testing…" else "Test the microphone", Modifier.fillMaxWidth(), enabled = !testing) {
        testing = true
        scope.launch {
            report = runCatching {
                com.masterchief.v2.voice.WakeWord.pausedWhile {
                    com.masterchief.v2.voice.LiveEar.micTest(context.applicationContext, voice.mic) { report = it }
                }
            }.getOrElse { "Test failed: ${it.message}" }
            testing = false
        }
    }
    if (report.isNotBlank()) Text(report, style = MaterialTheme.typography.bodySmall, color = Spartan.Text)
    Spacer(Modifier.height(6.dp))
}

/** Which engine runs voice conversations — the user's choice, never switched behind their back. */
@Composable
private fun EngineChoice(voice: VoiceSettings, onChange: (VoiceSettings) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    Text("VOICE CONVERSATION ENGINE", style = MaterialTheme.typography.labelMedium, color = Spartan.Text)
    Text(
        "Gemini Live: like a phone call — hears you the whole time, stops the instant you cut in, natural voice, almost no delay " +
            "(your Gemini key; audio is streamed to Gemini). Anything you ask to be done on the phone goes to the model you chose for " +
            "Master Chief in AI Core, just like a typed message. Standard: your own AI models (OpenRouter etc.) with speech recognition.",
        style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
    )
    Spacer(Modifier.height(4.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        HoloButton("Gemini Live", Modifier.weight(1f), filled = voice.liveVoice) { onChange(voice.copy(liveVoice = true)) }
        HoloButton("Standard", Modifier.weight(1f), filled = !voice.liveVoice) { onChange(voice.copy(liveVoice = false)) }
    }
    if (!voice.liveVoice) { Spacer(Modifier.height(6.dp)); return }
    Spacer(Modifier.height(6.dp))
    var models by androidx.compose.runtime.remember { mutableStateOf<List<String>>(emptyList()) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        models = runCatching { com.masterchief.v2.voice.LiveTalk.models(context.applicationContext) }.getOrDefault(emptyList())
    }
    Text("LIVE MODEL", style = MaterialTheme.typography.labelMedium, color = Spartan.Text)
    Spacer(Modifier.height(4.dp))
    (listOf("") + models.take(6)).chunked(2).forEach { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            row.forEach { m ->
                HoloButton(m.ifBlank { "Auto (best available)" }, Modifier.weight(1f), filled = voice.liveModel == m) { onChange(voice.copy(liveModel = m)) }
            }
            if (row.size == 1) Spacer(Modifier.weight(1f))
        }
        Spacer(Modifier.height(4.dp))
    }
    if (models.isEmpty()) Text("Loading the models your Gemini key can use…", style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
    Toggle(
        "If Gemini Live can't start, use Standard",
        "Off: you're told why and nothing switches. On: that conversation carries on with the standard engine instead.",
        voice.liveFallback
    ) { onChange(voice.copy(liveFallback = it)) }
}
