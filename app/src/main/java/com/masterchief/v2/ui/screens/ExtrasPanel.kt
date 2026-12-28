package com.masterchief.v2.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.masterchief.v2.BuildConfig
import com.masterchief.v2.extras.CallAnnouncer
import com.masterchief.v2.extras.LostPhone
import com.masterchief.v2.extras.Medals
import com.masterchief.v2.extras.Rampancy
import com.masterchief.v2.extras.RecorderService
import com.masterchief.v2.extras.ScamShield
import com.masterchief.v2.extras.Wellbeing
import com.masterchief.v2.security.Biometrics
import com.masterchief.v2.selfbuild.SelfBuild
import com.masterchief.v2.skills.Skills
import com.masterchief.v2.update.Brain
import com.masterchief.v2.update.CrashWatch
import com.masterchief.v2.update.Updater
import com.masterchief.v2.ui.components.HoloButton
import com.masterchief.v2.ui.components.HudPanel
import com.masterchief.v2.ui.components.Readout
import com.masterchief.v2.ui.theme.Spartan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ============================================================================ Extras (Phase 8)

@Composable
fun ExtrasPanel() {
    val context = LocalContext.current
    val tick = rememberResumeTick()
    val scope = rememberCoroutineScope()
    var change by remember { mutableIntStateOf(0) }
    val accent = Spartan.Visorgold
    fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
    var msg by remember { mutableStateOf("") }

    val lostPerms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { change++ }
    val stepPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { change++ }
    val micPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) msg = RecorderService.start(context, "Recording"); change++ }

    HudPanel(title = "Extras", trailing = "GUARDIAN · WELLBEING · MEDALS", accent = accent) {
        // ---------------- scam shield
        Section("SCAM SHIELD", accent)
        XToggle("Warn me about scam messages", "Checks texts and chats for fake bank alerts, prize and wallet scams and look-alike links. " +
            "Patterns update from the brain (${Brain.version(context)}).", ScamShield.on(context), accent) { ScamShield.setOn(context, it) }

        // ---------------- calls
        Section("CALLER ANNOUNCE", accent)
        Text("Says who's calling out loud — only when the ringer is on.", style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
        val mode = remember(change) { CallAnnouncer.mode(context) }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("always" to "Always", "driving" to "Driving", "off" to "Off").forEach { (k, l) ->
                HoloButton(l, Modifier.weight(1f), accent = accent, filled = mode == k) { CallAnnouncer.setMode(context, k); change++ }
            }
        }

        // ---------------- recorder
        Section("RECORDER", accent)
        Text("Meetings, lectures, memos: recorded on the phone, then transcribed with a summary and to-dos (needs the Gemini key). " +
            "Saved in Documents/SpartanOS/Recordings.", style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
        val recording = remember(tick, change) { RecorderService.active }
        HoloButton(if (recording) "■ STOP & TRANSCRIBE" else "● START RECORDING", Modifier.fillMaxWidth().padding(top = 6.dp),
            accent = if (recording) Spartan.Danger else accent, filled = recording) {
            if (recording) msg = RecorderService.stop(context)
            else if (granted(Manifest.permission.RECORD_AUDIO)) msg = RecorderService.start(context, "Recording")
            else micPerm.launch(Manifest.permission.RECORD_AUDIO)
            change++
        }

        // ---------------- lost phone
        Section("LOST-PHONE MODE", accent)
        val enabled = remember(change) { LostPhone.enabled(context) }
        val permsOk = remember(tick, change) { LostPhone.permissionsOk(context) }
        Text(
            if (enabled) "ON. From any phone, text “SPARTAN <your word> RING” (rings loudly, even on silent) or “SPARTAN <your word> LOCATE” " +
                "(replies with a map link and battery)." + (LostPhone.trusted(context).takeIf { it.isNotBlank() }?.let { " SIM-change alerts go to $it." } ?: "")
            else "Choose a secret word. If the phone is lost, text it from any phone to make it ring or reply with its location.",
            style = MaterialTheme.typography.bodySmall, color = if (enabled) Spartan.Ok else Spartan.TextDim,
        )
        var code by remember { mutableStateOf("") }
        var trusted by remember { mutableStateOf(LostPhone.trusted(context)) }
        XField(code, { code = it.replace(" ", "") }, "Secret word (4+ letters)", Modifier.fillMaxWidth().padding(top = 6.dp), secret = true)
        XField(trusted, { trusted = it }, "Trusted number for SIM-change alerts (optional)", Modifier.fillMaxWidth().padding(top = 6.dp))
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            HoloButton(if (enabled) "UPDATE" else "SWITCH ON", Modifier.weight(1f), accent = accent, enabled = code.length >= 4) {
                msg = LostPhone.setup(context, code, trusted); code = ""; change++
                if (!LostPhone.permissionsOk(context)) lostPerms.launch(arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS,
                    Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.READ_PHONE_STATE))
            }
            if (enabled) HoloButton("TURN OFF", Modifier.weight(1f), accent = Spartan.Danger) { msg = LostPhone.setup(context, "", null); change++ }
        }
        if (enabled && !permsOk) HoloButton("GRANT SMS + LOCATION", Modifier.fillMaxWidth().padding(top = 6.dp), accent = Spartan.Danger) {
            lostPerms.launch(arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS, Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.READ_PHONE_STATE))
        }
        if (enabled) HoloButton("TEST RING (5 s)", Modifier.fillMaxWidth().padding(top = 6.dp), accent = accent) { LostPhone.ring(context, 5); msg = "Ringing for 5 seconds at full alarm volume." }

        // ---------------- wellbeing
        Section("WELLBEING", accent)
        var health by remember { mutableStateOf("") }
        var screen by remember { mutableStateOf("") }
        val stepsOk = remember(tick, change) { granted(Manifest.permission.ACTIVITY_RECOGNITION) }
        LaunchedEffect(tick, change) {
            health = withContext(Dispatchers.IO) { runCatching { Wellbeing.phoneHealth(context).substringBefore("\n\nRAMPANCY").substringAfter("PHONE HEALTH\n") }.getOrDefault("") }
            screen = withContext(Dispatchers.IO) { runCatching { Wellbeing.screenTime(context, 1).lineSequence().first() }.getOrDefault("") }
            if (stepsOk) Wellbeing.sampleSteps(context)
        }
        Text(screen, style = MaterialTheme.typography.bodySmall, color = Spartan.Text)
        Text(health, style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim, modifier = Modifier.padding(top = 4.dp))
        if (stepsOk) {
            val today = remember(tick, change) { Wellbeing.steps(context, 1).lines().getOrNull(1)?.substringAfter(": ") ?: "0" }
            Readout("STEPS TODAY", today, Modifier.padding(top = 6.dp))
        } else HoloButton("COUNT MY STEPS", Modifier.fillMaxWidth().padding(top = 6.dp), accent = accent) { stepPerm.launch(Manifest.permission.ACTIVITY_RECOGNITION) }
        XToggle("Weekly debrief", "Sunday evening: screen time, steps, money and medals in one short report.",
            context.getSharedPreferences("wellbeing", 0).getBoolean("debrief_on", true), accent) {
            context.getSharedPreferences("wellbeing", 0).edit().putBoolean("debrief_on", it).apply()
        }

        // ---------------- AI health
        Section("AI HEALTH — RAMPANCY MONITOR", accent)
        val ramp = remember(tick) { Rampancy.report(context, 7) }
        Text(ramp, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp), color = Spartan.TextDim)

        // ---------------- power
        Section("POWER", accent)
        Text("Ask “turn my phone off”, “restart in 10 minutes” or “power off at 11pm”. To have the phone switch itself ON at a time, " +
            "ask Chief to set it — he uses the phone's own Scheduled power on/off setting (the only way a phone can turn itself on).",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
        val pendingPower = remember(tick, change) { com.masterchief.v2.screen.Power.pending(context) }
        if (pendingPower != null) Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Readout("SCHEDULED", pendingPower, Modifier.weight(1f), valueColor = Spartan.Visorgold)
            HoloButton("CANCEL", Modifier.weight(1f), accent = Spartan.Danger) { msg = com.masterchief.v2.screen.Power.cancel(context); change++ }
        }
        HoloButton("OPEN SCHEDULED POWER ON/OFF", Modifier.fillMaxWidth().padding(top = 6.dp), accent = accent) {
            val cn = com.masterchief.v2.screen.Power.scheduleScreen(context)
            val ok = cn != null && runCatching { context.startActivity(Intent().setComponent(cn).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
            if (!ok) {
                runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                msg = "Opened Settings — go to Additional settings → Scheduled power on/off (or search “Scheduled power”)."
            }
        }

        // ---------------- assistant & widget
        Section("ASSISTANT & WIDGET", accent)
        Text("Make Spartan OS the phone's digital assistant so long-pressing home or power opens Cortana listening. " +
            "Add the Spartan OS widget from the home screen (long-press → Widgets).", style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
        HoloButton("SET AS DEFAULT ASSISTANT", Modifier.fillMaxWidth().padding(top = 6.dp), accent = accent) {
            runCatching { context.startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                .recoverCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }

        // ---------------- medals
        Section("SERVICE MEDALS", accent)
        val earned = remember(tick, change) { Medals.all.count { Medals.earned(context, it.id) } }
        Text("$earned of ${Medals.all.size} earned", style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
        Medals.all.chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { m ->
                    val got = Medals.earned(context, m.id)
                    val prog = Medals.progress(context, m.id)
                    Column(
                        Modifier.weight(1f).border(1.dp, if (got) accent else Spartan.TextDim.copy(alpha = 0.3f))
                            .background(if (got) accent.copy(alpha = 0.10f) else Color.Transparent).padding(8.dp)
                    ) {
                        Text(m.icon + "  " + m.name.uppercase(), style = MaterialTheme.typography.labelMedium, color = if (got) accent else Spartan.TextDim)
                        Text(m.how + if (!got && m.goal > 1) " ($prog/${m.goal})" else "", style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.sp),
                            color = Spartan.TextDim)
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        if (msg.isNotBlank()) Text(msg, style = MaterialTheme.typography.bodySmall, color = accent, modifier = Modifier.padding(top = 8.dp))
    }
}

// ============================================================================ Updates, skills & self-build (Phase 9)

@Composable
fun UpdatesPanel() {
    val context = LocalContext.current
    val activity = context as? FragmentActivity
    val tick = rememberResumeTick()
    val scope = rememberCoroutineScope()
    var change by remember { mutableIntStateOf(0) }
    val accent = Spartan.HoloViolet
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    HudPanel(title = "Updates & Skills", trailing = "v${BuildConfig.VERSION_NAME}", accent = accent) {
        // ---------------- updates
        Section("UPDATES", accent)
        val status = remember(tick, change) { Updater.lastStatus(context) }
        Text(status.ifBlank { "You're on v${BuildConfig.VERSION_NAME}." }, style = MaterialTheme.typography.bodySmall, color = Spartan.Text)
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            HoloButton(if (busy) "…" else "CHECK", Modifier.weight(1f), accent = accent, enabled = !busy) {
                busy = true; scope.launch { msg = Updater.check(context, notify = false); busy = false; change++ }
            }
            HoloButton("INSTALL", Modifier.weight(1f), accent = accent, filled = true, enabled = !busy) {
                busy = true; scope.launch { msg = Updater.install(context); busy = false; change++ }
            }
        }
        XToggle("Check automatically", "Every 12 hours. You're told when there's an update; it never installs without you.",
            Updater.autoCheck(context), accent) { Updater.setAutoCheck(context, it) }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Readout("BRAIN", remember(change) { Brain.version(context) }, Modifier.weight(1f))
            HoloButton("UPDATE BRAIN", Modifier.weight(1f), accent = accent) { scope.launch { msg = Brain.refresh(context, force = true); change++ } }
        }
        var report by remember { mutableStateOf<String?>(null) }
        HoloButton(if (report == null) "CRASH REPORT" else "HIDE CRASH REPORT", Modifier.fillMaxWidth().padding(top = 6.dp), accent = Spartan.TextDim) {
            report = if (report == null) CrashWatch.report(context).ifBlank { "Nothing recorded: Spartan hasn't crashed lately." } else null
        }
        report?.let { r ->
            androidx.compose.foundation.text.selection.SelectionContainer {
                Text(r, style = MaterialTheme.typography.bodySmall, color = Spartan.Text, modifier = Modifier.padding(top = 6.dp))
            }
            HoloButton("COPY", Modifier.fillMaxWidth().padding(top = 4.dp), accent = accent) {
                context.getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText("Spartan OS crash report", "Spartan OS v${BuildConfig.VERSION_NAME}\n$r"))
                msg = "Copied"
            }
        }
        val crash = remember(tick, change) { CrashWatch.last(context) }
        if (crash != null) {
            Text("⚠ This version has crashed ${CrashWatch.count(context)} time(s).", style = MaterialTheme.typography.bodySmall, color = Spartan.Danger,
                modifier = Modifier.padding(top = 6.dp))
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                HoloButton("BUILD A FIX", Modifier.weight(1f), accent = Spartan.Danger) {
                    msg = SelfBuild.propose(context, "Fix this crash in Spartan OS:\n" + crash.take(2500)); change++
                }
                HoloButton("DISMISS", Modifier.weight(1f), accent = Spartan.TextDim) { CrashWatch.clear(context); change++ }
            }
        }

        // ---------------- skills
        Column(Modifier.onGloballyPositioned { SettingsJump.skillsY = it.positionInRoot().y }) { Section("SKILLS", accent) }
        val skills by Skills.list.collectAsState()
        LaunchedEffect(Unit) { Skills.all(context) }
        if (skills.isEmpty()) Text("Teach Cortana a routine: “when I say wind down, dim the screen, turn on Do Not Disturb and set an alarm for 6:30”. " +
            "New skills are off until you approve them: say or type “approve” and the skill's name, or use the button here.", style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
        skills.forEach { s ->
            Column(Modifier.fillMaxWidth().padding(top = 6.dp).border(1.dp, if (s.approved) accent.copy(alpha = 0.6f) else Spartan.Visorgold).padding(8.dp)) {
                Text(s.name.uppercase() + if (s.approved) "" else "  · AWAITING APPROVAL", style = MaterialTheme.typography.labelMedium,
                    color = if (s.approved) accent else Spartan.Visorgold)
                Text("Say “${s.trigger}”" + (Skills.whenText(s)?.let { " · runs $it" } ?: "") + (if (s.lastResult.isNotBlank()) " · last: ${s.lastResult}" else "") + " · ${s.persona.lowercase()}",
                    style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
                s.steps.forEachIndexed { i, st -> Text("${i + 1}. $st", style = MaterialTheme.typography.bodySmall, color = Spartan.Text) }
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (!s.approved) HoloButton("APPROVE", Modifier.weight(1f), accent = Spartan.Ok, filled = true) { Skills.approve(context, s.id, true) }
                    else HoloButton("PAUSE", Modifier.weight(1f), accent = accent) { Skills.approve(context, s.id, false) }
                    HoloButton("DELETE", Modifier.weight(1f), accent = Spartan.Danger) { Skills.delete(context, s.id) }
                }
                if (s.approved) Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val aloud = Skills.aloud(s)
                    HoloButton(if (aloud) "READ ALOUD: ON" else "READ ALOUD: OFF", Modifier.weight(1f), accent = if (aloud) Spartan.Ok else Spartan.TextDim) { Skills.setAloud(context, s.id, !aloud) }
                    HoloButton("RUN NOW", Modifier.weight(1f), accent = accent) {
                        com.masterchief.v2.skills.SkillJob.enqueue(context.applicationContext, s.id, System.currentTimeMillis())
                        android.widget.Toast.makeText(context, "Running “${s.name}”. It can take a minute or two.", android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

        // ---------------- self-build
        Section("SELF-BUILD", accent)
        Text("Ask Cortana for a new feature or fix and she writes the code herself. GitHub builds it on a side branch; nothing reaches the phone until " +
            "you review it here and approve with your fingerprint. The wallet, security, update and build code are protected.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
        val hasToken = remember(change) { SelfBuild.hasToken(context) }
        var token by remember { mutableStateOf("") }
        if (!hasToken) {
            Text("Needs a GitHub fine-grained token for the Masterchief-v2 repo only, with Contents: Read and write and Actions: Read. " +
                "github.com → Settings → Developer settings → Fine-grained tokens. It's stored encrypted on this phone, and also lets updates work while the repo is private.",
                style = MaterialTheme.typography.bodySmall, color = Spartan.Visorgold, modifier = Modifier.padding(top = 4.dp))
            XField(token, { token = it.trim() }, "github_pat_…", Modifier.fillMaxWidth().padding(top = 6.dp), secret = true)
            HoloButton("SAVE TOKEN", Modifier.fillMaxWidth().padding(top = 6.dp), accent = accent, enabled = token.length > 20) {
                SelfBuild.setToken(context, token); token = ""; change++
            }
        } else {
            val st by SelfBuild.state.collectAsState()
            LaunchedEffect(Unit) { SelfBuild.load(context) }
            var request by remember { mutableStateOf("") }
            if (st.phase in setOf("idle", "merged", "rejected", "failed")) {
                XField(request, { request = it }, "Describe a change, e.g. “add a button to copy a reply”", Modifier.fillMaxWidth().padding(top = 6.dp), single = false)
                HoloButton("BUILD IT", Modifier.fillMaxWidth().padding(top = 6.dp), accent = accent, enabled = request.length > 8) {
                    msg = SelfBuild.propose(context, request); request = ""
                }
            }
            if (st.phase != "idle") {
                Readout("STATUS", st.phase.uppercase() + if (st.attempts > 0) " · fix ${st.attempts}" else "", Modifier.padding(top = 6.dp),
                    valueColor = when (st.phase) { "ready" -> Spartan.Ok; "failed", "rejected" -> Spartan.Danger; else -> accent })
                Text("“${st.request.take(200)}”", style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
                if (st.summary.isNotBlank()) Text(st.summary, style = MaterialTheme.typography.bodyMedium, color = Spartan.Text, modifier = Modifier.padding(top = 4.dp))
                Text(st.log.takeLast(5).joinToString("\n"), style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp), color = Spartan.TextDim,
                    modifier = Modifier.padding(top = 4.dp))
                if (st.diff.isNotBlank() && st.phase in setOf("building", "fixing", "ready")) {
                    var show by remember { mutableStateOf(false) }
                    HoloButton(if (show) "HIDE CHANGES" else "VIEW CHANGES", Modifier.fillMaxWidth().padding(top = 6.dp), accent = accent) { show = !show }
                    if (show) Box(Modifier.fillMaxWidth().heightIn(max = 320.dp).background(Spartan.Void).padding(6.dp)
                        .verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState())) {
                        Text(st.diff, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 10.sp), color = Spartan.Text)
                    }
                }
                if (st.phase == "ready") Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HoloButton("APPROVE & SHIP", Modifier.weight(1f), accent = Spartan.Ok, filled = true, enabled = !busy) {
                        val go = { busy = true; scope.launch { msg = SelfBuild.approve(context); busy = false } ; Unit }
                        if (activity != null) Biometrics.authenticate(activity, "Approve this change to Spartan OS", st.summary.take(80), onOk = go, onFail = { msg = "Not approved: $it" })
                        else msg = "Couldn't show the fingerprint check."
                    }
                    HoloButton("REJECT", Modifier.weight(1f), accent = Spartan.Danger, enabled = !busy) { scope.launch { msg = SelfBuild.reject(context) } }
                }
                if (st.phase in setOf("building", "fixing", "working")) HoloButton("CANCEL", Modifier.fillMaxWidth().padding(top = 6.dp), accent = Spartan.Danger) {
                    scope.launch { msg = SelfBuild.reject(context) }
                }
            }
            HoloButton("REMOVE GITHUB TOKEN", Modifier.fillMaxWidth().padding(top = 10.dp), accent = Spartan.TextDim) { SelfBuild.setToken(context, ""); change++ }
        }
        if (msg.isNotBlank()) Text(msg, style = MaterialTheme.typography.bodySmall, color = accent, modifier = Modifier.padding(top = 8.dp))
    }
}

// ============================================================================ bits

@Composable
private fun Section(title: String, accent: Color) {
    Spacer(Modifier.height(14.dp))
    Text(title, style = MaterialTheme.typography.labelMedium, color = accent)
    Spacer(Modifier.height(2.dp))
}

@Composable
private fun XToggle(title: String, sub: String, value: Boolean, accent: Color, onChange: (Boolean) -> Unit) {
    var v by remember(value) { mutableStateOf(value) }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = Spartan.Text)
            Text(sub, style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = v, onCheckedChange = { v = it; onChange(it) },
            colors = SwitchDefaults.colors(checkedThumbColor = accent, checkedTrackColor = accent.copy(alpha = 0.35f)))
    }
}

@Composable
private fun XField(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier, secret: Boolean = false, single: Boolean = true) {
    Box(modifier.background(Spartan.Panel).padding(horizontal = 10.dp, vertical = 9.dp)) {
        BasicTextField(
            value = value, onValueChange = onChange, singleLine = single, minLines = if (single) 1 else 2,
            textStyle = MaterialTheme.typography.labelMedium.copy(color = Spartan.Text, textAlign = TextAlign.Start),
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
