package com.masterchief.v2.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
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
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.data.SecuritySettings
import com.masterchief.v2.security.Biometrics
import com.masterchief.v2.ui.components.HoloButton
import com.masterchief.v2.ui.components.HudPanel
import com.masterchief.v2.ui.components.Readout
import com.masterchief.v2.ui.components.SegmentBar
import com.masterchief.v2.ui.theme.Spartan
import com.masterchief.v2.voice.VoicePrint
import com.masterchief.v2.voice.WakeWord
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun SecurityPanel(sec: SecuritySettings) {
    val context = LocalContext.current
    val activity = context as? FragmentActivity
    val scope = rememberCoroutineScope()
    val repo = SpartanApp.instance.settings
    val tick = rememberResumeTick()
    val bioText = remember(tick) { Biometrics.describe(context) }
    val bioReady = remember(tick) { Biometrics.problem(context) == null }

    LaunchedEffect(Unit) { VoicePrint.refresh(context) }
    val spkModel by VoicePrint.modelState.collectAsState()
    val wakeModel by WakeWord.state.collectAsState()
    val print by VoicePrint.print.collectAsState()

    var job by remember { mutableStateOf<Job?>(null) }
    var step by remember { mutableStateOf(-1) }          // enrolment step, -1 = idle
    var prompt by remember { mutableStateOf("") }
    var level by remember { mutableFloatStateOf(0f) }
    var message by remember { mutableStateOf<String?>(null) }
    var testResult by remember { mutableStateOf<Pair<Double, Double>?>(null) }

    fun save(s: SecuritySettings) = scope.launch { repo.setSecurity(s) }

    /** Changes that weaken protection need the fingerprint first. */
    fun guarded(title: String, action: () -> Unit) {
        if (activity != null && bioReady) Biometrics.authenticate(activity, title, onOk = action,
            onFail = { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() })
        else Toast.makeText(context, Biometrics.problem(context) ?: "Unavailable", Toast.LENGTH_LONG).show()
    }

    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok) message = "⚠ Microphone permission is needed for the voice signature"
    }
    fun hasMic() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun enroll() {
        if (!hasMic()) { mic.launch(Manifest.permission.RECORD_AUDIO); return }
        job = scope.launch {
            message = null; testResult = null
            val samples = mutableListOf<VoicePrint.Vec>()
            WakeWord.pausedWhile {
                var i = 0
                var tries = 0
                while (i < VoicePrint.PROMPTS.size) {
                    step = i; prompt = VoicePrint.PROMPTS[i]
                    delay(700)
                    when (val c = VoicePrint.capture(context, onLevel = { level = it })) {
                        is VoicePrint.Capture.Ok -> { samples += c.vector; i++; tries = 0; message = "✓ Got it" }
                        is VoicePrint.Capture.Failed -> {
                            message = "⚠ ${c.reason}"
                            if (++tries >= 3) { step = -1; return@pausedWhile }
                        }
                    }
                    level = 0f
                }
            }
            if (samples.size == VoicePrint.PROMPTS.size) {
                VoicePrint.enroll(context, samples)
                message = "Voiceprint saved ✓ — now tap Test my voice, then switch on the voice lock"
            }
            step = -1
        }
    }

    fun test() {
        val p = print ?: return
        if (!hasMic()) { mic.launch(Manifest.permission.RECORD_AUDIO); return }
        job = scope.launch {
            message = null; testResult = null
            step = -2; prompt = "Say “Hey Cortana”"
            val c = WakeWord.pausedWhile { VoicePrint.capture(context, onLevel = { level = it }) }
            level = 0f; step = -1
            when (c) {
                is VoicePrint.Capture.Ok -> testResult = VoicePrint.score(p, c.vector, sec.voiceStrictness)
                is VoicePrint.Capture.Failed -> message = "⚠ ${c.reason}"
            }
        }
    }

    HudPanel(title = "Identity & Security", accent = Spartan.Visorgold) {
        // ---------- biometrics ----------
        Text("BIOMETRICS", style = MaterialTheme.typography.titleSmall, color = Spartan.Visorgold)
        Text(bioText, style = MaterialTheme.typography.bodySmall, color = if (bioReady) Spartan.Ok else Spartan.Danger)
        Spacer(Modifier.height(6.dp))
        SecToggle("Fingerprint to send", "Every email or message sent for you needs your fingerprint", sec.approveWithBiometric) { on ->
            if (on) save(sec.copy(approveWithBiometric = true))
            else guarded("Turn off fingerprint for sending") { save(sec.copy(approveWithBiometric = false)) }
        }
        SecToggle("Lock Spartan OS", "Fingerprint to open the app (after 1 minute away)", sec.appLock) { on ->
            guarded(if (on) "Turn on app lock" else "Turn off app lock") { save(sec.copy(appLock = on)) }
        }

        Spacer(Modifier.height(14.dp))
        // ---------- voice signature ----------
        Text("VOICE SIGNATURE", style = MaterialTheme.typography.titleSmall, color = Spartan.Holo)
        Text(
            "Cortana learns your voice from 6 short phrases, then the wake word answers only you — not the TV or other people. " +
                "Runs offline on the phone. It's a filter, not a lock: sending and money always need your fingerprint.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
        Spacer(Modifier.height(8.dp))

        when {
            wakeModel != WakeWord.ModelState.Ready ->
                Text("First install the wake word engine in the Voice panel below.", style = MaterialTheme.typography.labelMedium, color = Spartan.Visorgold)
            spkModel is WakeWord.ModelState.Downloading -> {
                Readout("Downloading voice engine", "${((spkModel as WakeWord.ModelState.Downloading).progress * 100).toInt()}%")
                Spacer(Modifier.height(6.dp))
                SegmentBar((spkModel as WakeWord.ModelState.Downloading).progress, Modifier.fillMaxWidth(), Spartan.Holo)
            }
            spkModel != WakeWord.ModelState.Ready -> {
                (spkModel as? WakeWord.ModelState.Failed)?.let {
                    Text("⚠ ${it.reason}", style = MaterialTheme.typography.labelMedium, color = Spartan.Danger)
                    Spacer(Modifier.height(6.dp))
                }
                HoloButton("Install voice signature engine (13 MB)", Modifier.fillMaxWidth(), filled = true) {
                    scope.launch { VoicePrint.download(context) }
                }
            }
            step >= 0 || step == -2 -> {
                // recording
                if (step >= 0) Readout("Phrase ${step + 1} of ${VoicePrint.PROMPTS.size}", "")
                Spacer(Modifier.height(6.dp))
                Text(if (step >= 0) "Say: “$prompt”" else prompt, style = MaterialTheme.typography.headlineSmall, color = Spartan.Holo)
                Spacer(Modifier.height(8.dp))
                SegmentBar(level, Modifier.fillMaxWidth(), Spartan.Ok)
                Spacer(Modifier.height(8.dp))
                HoloButton("Stop", Modifier.fillMaxWidth(), accent = Spartan.TextDim) { job?.cancel(); step = -1; level = 0f }
            }
            else -> {
                val p = print
                Readout("Voiceprint", if (p == null) "NOT RECORDED" else "ENROLLED · ${p.count} PHRASES", valueColor = if (p == null) Spartan.Danger else Spartan.Ok)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    HoloButton(if (p == null) "Record my voice" else "Re-record", Modifier.weight(1f), filled = p == null) { enroll() }
                    if (p != null) HoloButton("Test my voice", Modifier.weight(1f)) { test() }
                }
                if (p != null) {
                    Spacer(Modifier.height(10.dp))
                    SecToggle("Answer only my voice", "Wake word ignores voices that don't match", sec.voiceLock) { on ->
                        if (!WakeWord.isListening && on) message = "Note: switch on the wake word in the Voice panel too"
                        save(sec.copy(voiceLock = on))
                    }
                    Spacer(Modifier.height(4.dp))
                    Readout("Strictness", when {
                        sec.voiceStrictness < 0.34f -> "RELAXED"
                        sec.voiceStrictness < 0.67f -> "BALANCED"
                        else -> "STRICT"
                    })
                    var strict by remember(sec.voiceStrictness) { mutableFloatStateOf(sec.voiceStrictness) }
                    Slider(
                        value = strict, onValueChange = { strict = it },
                        onValueChangeFinished = { save(sec.copy(voiceStrictness = strict)) },
                        colors = SliderDefaults.colors(thumbColor = Spartan.Holo, activeTrackColor = Spartan.Holo)
                    )
                    Text(
                        "If Cortana ignores you, go more relaxed. If she answers other people, go stricter or re-record in a quiet room.",
                        style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "While the phone is playing a video or music, the strictest check is always used. If it still wakes for " +
                            "someone else, say “that wasn't me” (or tap below) and that voice is turned away from then on.",
                        style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
                    )
                    var notMe by remember { mutableStateOf(VoicePrint.notMeCount(context)) }
                    Readout("Voices learned as not you", "$notMe")
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        HoloButton("Last wake wasn't me", Modifier.weight(1f)) {
                            message = VoicePrint.markNotMe(context); notMe = VoicePrint.notMeCount(context)
                        }
                        if (notMe > 0) HoloButton("Forget them", Modifier.weight(1f), accent = Spartan.TextDim) {
                            VoicePrint.clearNotMe(context); notMe = 0
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    HoloButton("Delete voiceprint", Modifier.fillMaxWidth(), accent = Spartan.Danger) {
                        VoicePrint.delete(context); save(sec.copy(voiceLock = false)); testResult = null
                    }
                }
            }
        }
        testResult?.let { (d, lim) ->
            Spacer(Modifier.height(8.dp))
            val ok = d <= lim
            val score = ((1 - d) * 100).toInt().coerceIn(0, 100)
            val need = ((1 - lim) * 100).toInt().coerceIn(0, 100)
            Text(
                if (ok) "✓ RECOGNISED — match $score% (needs $need%)" else "✗ NOT RECOGNISED — match $score% (needs $need%)",
                style = MaterialTheme.typography.titleSmall, color = if (ok) Spartan.Ok else Spartan.Danger
            )
        }
        message?.let {
            Spacer(Modifier.height(6.dp))
            Text(it, style = MaterialTheme.typography.labelMedium, color = if (it.startsWith("⚠")) Spartan.Danger else Spartan.Ok)
        }
    }
}

@Composable
private fun SecToggle(title: String, sub: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title.uppercase(), style = MaterialTheme.typography.labelMedium, color = Spartan.Text)
            Text(sub, style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
        }
        Spacer(Modifier.width(10.dp))
        Switch(
            checked = value, onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedTrackColor = Spartan.Holo.copy(alpha = 0.5f), checkedThumbColor = Spartan.Holo, uncheckedTrackColor = Color.Transparent)
        )
    }
}
