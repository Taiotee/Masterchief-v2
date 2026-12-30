package com.masterchief.v2.ui.screens

import android.Manifest
import android.app.TimePickerDialog
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.masterchief.v2.auto.AutoPrefs
import com.masterchief.v2.auto.BriefingWorker
import com.masterchief.v2.auto.Reminders
import com.masterchief.v2.auto.Routines
import com.masterchief.v2.phone.Capability
import com.masterchief.v2.ui.components.HoloButton
import com.masterchief.v2.ui.components.HudPanel
import com.masterchief.v2.ui.components.Readout
import com.masterchief.v2.ui.theme.Spartan
import kotlinx.coroutines.launch

@Composable
fun AutomationsPanel() {
    val context = LocalContext.current
    val tick = rememberResumeTick()
    val scope = rememberCoroutineScope()
    var change by remember { mutableIntStateOf(0) }
    fun changed() { change++; Routines.schedule(context.applicationContext) }

    val saved by Reminders.changes.collectAsState()
    val reminders = remember(tick, change, saved) { Reminders.all(context) }
    var city by remember { mutableStateOf(AutoPrefs.city(context)) }
    val accent = Spartan.Visorgold

    HudPanel(title = "Automations", trailing = "${reminders.size} REMINDERS", accent = accent) {
        Text(
            "Things Cortana does by herself: reminders, a morning briefing, Night and Drive routines, and a notification manager. " +
                "Just ask — “remind me to call Mum at 6”, “night mode”, “mute Temu notifications”, “brief me”.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )

        // ---------------- proactive
        Spacer(Modifier.height(12.dp))
        Text("CORTANA SPEAKS UP", style = MaterialTheme.typography.titleSmall, color = accent)
        Text(
            "She looks over your phone every hour — and soon after a person, a bank or a missed call — and tells you when something " +
                "needs you: someone waiting on a reply, a call you haven't returned, something coming up, a bill, a birthday. " +
                "She stays quiet at night and in Do Not Disturb, never repeats herself, and learns from “Not useful”.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
        key(change) {
            AutoToggle("Proactive nudges", "💡 notifications and notes in Cortana's chat.", com.masterchief.v2.auto.Proactive.enabled(context)) {
                com.masterchief.v2.auto.Proactive.setEnabled(context, it); changed()
            }
            AutoToggle("Speak urgent ones", "Say urgent nudges out loud (never in quiet hours).", com.masterchief.v2.auto.Proactive.speakUrgent(context)) {
                com.masterchief.v2.auto.Proactive.setSpeakUrgent(context, it); changed()
            }
        }
        // ---------------- in a pocket
        key(change) {
            AutoToggle("Only vibrate in my pocket", "In a pocket or bag, reminders, nudges, the briefing and callers' names aren't said out loud: the phone vibrates twice. " +
                "With earbuds in she speaks in your ear. When you ask her something she answers as usual, and Drive mode still reads messages aloud.",
                com.masterchief.v2.auto.Pocket.on(context)) { com.masterchief.v2.auto.Pocket.setOn(context, it); changed() }
        }
        key(change) {
            AutoToggle("Stay quiet on silent", "On silent, vibrate or Do Not Disturb she doesn't speak up by herself. Reminders give one short buzz; urgent ones, timers and parking running out give three long ones, " +
                "again every few minutes until you open or clear them, three times at most. In Do Not Disturb only those buzz. The same person ringing twice within ten minutes buzzes too. The morning and news briefings are still read out. When you speak to her she always answers out loud, but codes, your account and other people's messages stay in the chat unless you say “read it out”.",
                com.masterchief.v2.auto.Pocket.hush(context)) { com.masterchief.v2.auto.Pocket.setHush(context, it); changed() }
        }
        var pocketTest by remember { mutableStateOf("") }
        var testing by remember { mutableStateOf(false) }
        HoloButton(if (testing) "Lock it and put it in your pocket…" else "Test it (10 seconds)", Modifier.fillMaxWidth(), accent = accent, enabled = !testing) {
            testing = true; pocketTest = ""
            scope.launch { try { pocketTest = com.masterchief.v2.auto.Pocket.test(context.applicationContext) } finally { testing = false } }
        }
        if (pocketTest.isNotEmpty()) Text(pocketTest, style = MaterialTheme.typography.bodySmall, color = Spartan.Text)
        Spacer(Modifier.height(8.dp))
        val level = remember(change) { com.masterchief.v2.auto.Proactive.level(context) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("urgent" to "Urgent only", "balanced" to "Balanced", "chatty" to "More").forEach { (k, label) ->
                HoloButton(label, Modifier.weight(1f), accent = accent, filled = level == k) { com.masterchief.v2.auto.Proactive.setLevel(context, k); changed() }
            }
        }
        val (lastAt, lastNote) = remember(tick, change) { com.masterchief.v2.auto.Proactive.lastCheck(context) }
        Readout("Last look", if (lastAt == 0L) "NOT YET" else java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.getDefault()).format(java.util.Date(lastAt)) + " · " + lastNote)
        val recentNudges = remember(tick, change) { com.masterchief.v2.auto.Proactive.history(context).takeLast(4).reversed() }
        recentNudges.forEach { n ->
            Text(
                "💡 " + java.text.SimpleDateFormat("EEE HH:mm", java.util.Locale.getDefault()).format(java.util.Date(n.time)) + " · " + n.title +
                    (if (n.feedback.isNotBlank()) " (${n.feedback})" else ""),
                style = MaterialTheme.typography.bodySmall, color = Spartan.Text
            )
        }
        Spacer(Modifier.height(6.dp))
        HoloButton("Check now", Modifier.fillMaxWidth(), accent = accent) {
            com.masterchief.v2.auto.Proactive.checkNow(context.applicationContext)
            android.widget.Toast.makeText(context, "Cortana is looking over your phone…", android.widget.Toast.LENGTH_SHORT).show()
        }

        // ---------------- on her own
        Spacer(Modifier.height(12.dp))
        CarePanel(accent, tick)

        // ---------------- parking
        Spacer(Modifier.height(12.dp))
        ParkingPanel(accent, tick)

        // ---------------- follow-ups
        Spacer(Modifier.height(12.dp))
        Text("KEEPING AN EYE ON", style = MaterialTheme.typography.titleSmall, color = accent)
        Text(
            "Unfinished business she noted by herself from what you did together, brought up once, in time. Each evening she looks back over the day. " +
                "Works while “Proactive nudges” and “Learn from conversations” (AI & memory → Memory) are on. The list stays on this phone.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
        val follow = remember(tick, change) { com.masterchief.v2.memory.FollowUps.open(context) }
        follow.take(12).forEach { f ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("• " + com.masterchief.v2.memory.FollowUps.line(f), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Spartan.Text)
                Text("DROP", Modifier.clickable { com.masterchief.v2.memory.FollowUps.close(context, f.id); changed() }.padding(10.dp), style = MaterialTheme.typography.labelMedium, color = Spartan.Danger)
            }
        }
        if (follow.isEmpty()) Text("Nothing right now.", style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
        remember(tick, change) { com.masterchief.v2.memory.FollowUps.self(context).takeLast(3) }.let { l ->
            if (l.isNotEmpty()) {
                Text("WHERE I FELL SHORT", Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelMedium, color = accent)
                l.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim) }
            }
        }

        // ---------------- briefing
        Spacer(Modifier.height(12.dp))
        Text("MORNING BRIEFING", style = MaterialTheme.typography.titleSmall, color = accent)
        key(change) {
            AutoToggle("Daily briefing", "At wake-up time: weather, schedule, reminders, what came in overnight, email.", AutoPrefs.briefingOn(context)) {
                AutoPrefs.setBriefingOn(context, it); changed()
            }
            AutoToggle("Read it aloud", "Cortana speaks the briefing when it arrives.", AutoPrefs.briefingSpeak(context)) { AutoPrefs.setBriefingSpeak(context, it); changed() }
            val heard = AutoPrefs.readOut(context)
            if (heard.isNotBlank()) Text("Last one, $heard", style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
            if (AutoPrefs.ownBriefing(context)) Text("You also have a briefing in your scheduled jobs. That one is read aloud too.", style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
            AutoToggle("Email it to me", "Also sent to your own primary inbox (only to you).", AutoPrefs.briefingEmail(context)) { AutoPrefs.setBriefingEmail(context, it); changed() }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("WAKE-UP TIME", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = Spartan.Text)
            HoloButton(AutoPrefs.hhmm(remember(change) { AutoPrefs.wakeTime(context) }), accent = accent) {
                val t = AutoPrefs.wakeTime(context)
                TimePickerDialog(context, { _, h, m -> AutoPrefs.setWakeTime(context, h * 60 + m); changed() }, t / 60, t % 60, true).show()
            }
        }
        Spacer(Modifier.height(6.dp))
        Text("CITY FOR WEATHER", style = MaterialTheme.typography.labelMedium, color = Spartan.Text)
        HudPanel(Modifier.fillMaxWidth(), accent = Spartan.TextDim, contentPadding = 10.dp, cut = 8.dp) {
            BasicTextField(
                value = city,
                onValueChange = { city = it; AutoPrefs.setCity(context, it) },
                singleLine = true,
                textStyle = MaterialTheme.typography.labelMedium.copy(color = Spartan.Text),
                cursorBrush = SolidColor(accent),
                modifier = Modifier.fillMaxWidth(),
                decorationBox = { inner ->
                    if (city.isEmpty()) Text("e.g. Lagos", style = MaterialTheme.typography.labelMedium, color = Spartan.TextDim)
                    inner()
                }
            )
        }
        Spacer(Modifier.height(6.dp))
        HoloButton("Brief me now", Modifier.fillMaxWidth(), accent = accent) {
            BriefingWorker.runNow(context.applicationContext)
            android.widget.Toast.makeText(context, "Preparing your briefing — it'll appear as a notification and in Cortana's chat.", android.widget.Toast.LENGTH_LONG).show()
        }

        // ---------------- routines
        Spacer(Modifier.height(12.dp))
        Text("ROUTINES", style = MaterialTheme.typography.titleSmall, color = accent)
        key(change) {
            AutoToggle(
                "Night mode every night",
                "At bedtime: dim screen, Do Not Disturb, wake word quiet until wake-up. At wake-up: everything back + briefing.",
                AutoPrefs.nightOn(context)
            ) { AutoPrefs.setNightOn(context, it); changed() }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("BEDTIME", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = Spartan.Text)
            HoloButton(AutoPrefs.hhmm(remember(change) { AutoPrefs.nightTime(context) }), accent = accent) {
                val t = AutoPrefs.nightTime(context)
                TimePickerDialog(context, { _, h, m -> AutoPrefs.setNightTime(context, h * 60 + m); changed() }, t / 60, t % 60, true).show()
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("night" to "Night", "drive" to "Drive", "normal" to "Normal").forEach { (key, label) ->
                HoloButton(label, Modifier.weight(1f), accent = accent, filled = key == "drive" && AutoPrefs.driving(context) && change >= 0) {
                    scope.launch {
                        val r = Routines.run(context.applicationContext, key)
                        android.widget.Toast.makeText(context, r, android.widget.Toast.LENGTH_LONG).show()
                        changed()
                    }
                }
            }
        }
        val needs = listOfNotNull(
            "Brightness & settings".takeIf { !Capability.SYSTEM_SETTINGS.granted(context) },
            "Do Not Disturb".takeIf { !Capability.DND.granted(context) },
            "Run in background".takeIf { !Capability.BACKGROUND.granted(context) },
        )
        if (needs.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text("For routines and reminders to work fully, grant in Phone Access: " + needs.joinToString(", "), style = MaterialTheme.typography.bodySmall, color = Spartan.Visorgold)
        }

        // ---------------- notifications (own panel now)
        Spacer(Modifier.height(12.dp))
        Text("NOTIFICATIONS", style = MaterialTheme.typography.titleSmall, color = accent)
        Text("The notification manager, VIPs, limits and the digest have their own panel: Notifications, just below.", style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)

        // ---------------- reminders
        Spacer(Modifier.height(12.dp))
        Text("REMINDERS", style = MaterialTheme.typography.titleSmall, color = accent)
        if (reminders.isEmpty()) Text("None yet — ask Cortana: “remind me to pay rent on the 1st at 9am”.", style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
        else Text("Tap Urgent, or say “it's urgent”, and that reminder vibrates as well as being spoken. In your pocket it only vibrates.", style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
        reminders.forEach { r ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(Reminders.describe(r), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Spartan.Text)
                Spacer(Modifier.width(6.dp))
                HoloButton("Urgent", accent = if (r.urgent) accent else Spartan.TextDim, filled = r.urgent) { Reminders.setUrgent(context, setOf(r.id), !r.urgent); changed() }
                Spacer(Modifier.width(6.dp))
                HoloButton("✕", accent = Spartan.TextDim) { Reminders.remove(context, setOf(r.id)); changed() }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
private fun key(change: Int, content: @Composable () -> Unit) = androidx.compose.runtime.key(change) { content() }

@Composable
internal fun AutoToggle(title: String, sub: String, value: Boolean, onChange: (Boolean) -> Unit) {
    var v by remember(value) { mutableStateOf(value) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title.uppercase(), style = MaterialTheme.typography.labelMedium, color = Spartan.Text)
            Text(sub, style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
        }
        Spacer(Modifier.width(10.dp))
        Switch(
            checked = v, onCheckedChange = { v = it; onChange(it) },
            colors = SwitchDefaults.colors(checkedTrackColor = Spartan.Visorgold.copy(alpha = 0.5f), checkedThumbColor = Spartan.Visorgold)
        )
    }
    Spacer(Modifier.height(4.dp))
}

/** Cortana bringing things up like a friend: her switches, what came of her last thought, what she's coming back to, and what she leaves alone. */
@Composable
private fun CarePanel(accent: androidx.compose.ui.graphics.Color, tick: Int) {
    val context = LocalContext.current
    val c = context.applicationContext
    val care = com.masterchief.v2.memory.Care
    val where = com.masterchief.v2.phone.Where
    val scope = rememberCoroutineScope()
    var change by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var came by remember { mutableStateOf("") }
    val always = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { change++ }
    val locate = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { if (where.allowed(c)) always.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION); change++ }

    Text("CORTANA, ON HER OWN", style = MaterialTheme.typography.titleSmall, color = accent)
    Text(
        "Now and then she thinks about you as a whole and picks one thing worth saying: urgent, important or simply interesting. She looks things up first, writes to you in her chat, " +
            "and mostly decides to say nothing. At most one a day (two with “More”, none with “Urgent only”), and fewer if you don't answer. She learns from what you answer. " +
            "She can tell you how she knows, and drops a subject when you say so. " +
            "For this, your chats with Spartan, memory, calendar, and who or what notified you go to your online AI. Health, money and what people wrote to you are left out.",
        style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
    )
    androidx.compose.runtime.key(change, tick) {
        AutoToggle("Bring things up", "Needs “Proactive nudges” to be on too.", care.on(c)) { care.setOn(c, it); change++ }
        AutoToggle("Look at my email for this", "Only sender and subject of emails that look like bookings, deliveries or plans.", care.email(c)) { care.setEmail(c, it); change++ }
        AutoToggle("Use my rough area", "The part of town you're in, to look up places and weather near you. Never your address.", care.area(c)) {
            care.setArea(c, it); change++
            if (it && !where.allowed(c)) locate.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
        }
        if (care.area(c) && !where.always(c)) HoloButton("Location: choose “Allow all the time”", Modifier.fillMaxWidth(), accent = Spartan.Danger) {
            if (where.allowed(c)) always.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            else locate.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
        }
    }
    val (at, what) = remember(change, tick, busy) { care.last(c) }
    if (at > 0) Text("Last thought, " + java.text.SimpleDateFormat("EEE HH:mm", java.util.Locale.getDefault()).format(java.util.Date(at)) + ": " + what, style = MaterialTheme.typography.bodySmall, color = Spartan.Text)
    Spacer(Modifier.height(6.dp))
    HoloButton(if (busy) "She's thinking…" else "Think now", Modifier.fillMaxWidth(), accent = accent, enabled = !busy) {
        busy = true; came = ""
        scope.launch { try { came = care.now(c) } finally { busy = false; change++ } }
    }
    if (came.isNotEmpty()) Text(came, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = Spartan.Text)

    val later = remember(change, tick) { care.later(c) }
    if (later.isNotEmpty()) Text("COMING BACK TO", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelMedium, color = accent)
    later.take(8).forEach { l ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("• ${l.about}, ${l.at.format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM HH:mm"))} (from ${l.how})", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Spartan.Text)
            Text("DROP", Modifier.clickable { care.drop(c, l.id); change++ }.padding(10.dp), style = MaterialTheme.typography.labelMedium, color = Spartan.Danger)
        }
    }
    val stopped = remember(change, tick) { care.stopped(c) }
    if (stopped.isNotEmpty()) Text("LEAVING ALONE", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelMedium, color = accent)
    stopped.takeLast(12).forEach { s ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("• $s", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Spartan.Text)
            Text("ALLOW", Modifier.clickable { care.allow(c, s); change++ }.padding(10.dp), style = MaterialTheme.typography.labelMedium, color = Spartan.Holo)
        }
    }
}
