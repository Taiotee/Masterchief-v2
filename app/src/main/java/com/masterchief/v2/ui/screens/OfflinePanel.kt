package com.masterchief.v2.ui.screens

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.masterchief.v2.local.Brain
import com.masterchief.v2.local.LearnRules
import com.masterchief.v2.local.Learned
import com.masterchief.v2.local.Offline
import com.masterchief.v2.local.Talk
import com.masterchief.v2.local.Reflex
import com.masterchief.v2.ui.components.HoloButton
import com.masterchief.v2.ui.components.HudPanel
import com.masterchief.v2.ui.theme.Spartan
import com.masterchief.v2.voice.WakeWord.ModelState
import kotlinx.coroutines.launch

/** Systems → AI & memory → On this phone: commands Spartan carries out without the AI, and the words it has learned. */
@Composable
internal fun OfflinePanel() {
    val c = LocalContext.current.applicationContext
    val mode by remember { Offline.mode(c) }.collectAsState()
    val learned by remember { Learned.all(c) }.collectAsState()
    HudPanel(title = "Offline commands", accent = Spartan.Holo) {
        Text(Reflex.HELP, style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
        Spacer(Modifier.height(8.dp))
        Text("DO CLEAR COMMANDS WITHOUT THE AI", style = MaterialTheme.typography.titleSmall, color = Spartan.Text)
        Offline.Mode.entries.forEach { m ->
            val on = m == mode
            Column(Modifier.fillMaxWidth().clickable { Offline.setMode(c, m) }.padding(vertical = 6.dp)) {
                Text((if (on) "◉ " else "○ ") + m.label, style = MaterialTheme.typography.titleSmall, color = if (on) Spartan.Holo else Spartan.Text)
                Text(m.what, style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
            }
        }
        Text(
            "Reminders, alarms and timers are read back and saved only after you say yes. Messages still need the internet and your spoken approval. " +
                "Voice needs the wake word's voice file (Systems → Voice & sound → Voice).",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
    }
    Spacer(Modifier.height(10.dp))
    BrainPanel(c)
    Spacer(Modifier.height(10.dp))
    TalkPanel(c)
    Spacer(Modifier.height(10.dp))
    HudPanel(title = "Learned from you", accent = Spartan.HoloViolet, trailing = "${learned.size}") {
        Text(
            "When the AI carries out a simple command well, Spartan remembers your words for it. After one success it can do it without internet; " +
                "after two it does it at once. Only opening apps, night/drive mode, brightness and Do Not Disturb can be learned. This list stays on your phone. " +
                "Say “that's wrong” to make it stop using the last one.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
        learned.take(60).forEach { e ->
            Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("“${e.phrase}”", style = MaterialTheme.typography.titleSmall, color = Spartan.Text)
                    Text(
                        e.what + " · " + when {
                            LearnRules.usable(e.times, false) -> "done at once"
                            LearnRules.usable(e.times, true) -> "without internet"
                            else -> "stopped: you said it was wrong"
                        },
                        style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
                    )
                }
                Text("FORGET", Modifier.clickable { Learned.forget(c, e.phrase) }.padding(10.dp), style = MaterialTheme.typography.labelMedium, color = Spartan.Danger)
            }
        }
        if (learned.isEmpty()) Text("Nothing yet.", Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
        else {
            Spacer(Modifier.height(6.dp))
            HoloButton("Forget all", Modifier.fillMaxWidth(), accent = Spartan.Danger) { Learned.forgetAll(c) }
        }
    }
}

/** The small AI that lives on this phone: fetch it, try it, remove it. */
@Composable
private fun BrainPanel(c: Context) {
    val state by remember { Brain.state(c) }.collectAsState()
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var result by remember { mutableStateOf("") }
    HudPanel(title = "Spartan's own AI", accent = Spartan.Ok, trailing = if (state == ModelState.Ready) "ON THIS PHONE" else "") {
        Text(
            "Understands the offline commands however you put them: “my screen is too bright”, “nobody should disturb me”, “did anyone try to call”. " +
                "It steps in only when there's no internet, and nothing you say to it leaves the phone. It asks before it changes anything. " +
                "It can't chat, answer questions, or send messages.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
        Spacer(Modifier.height(8.dp))
        when (val s = state) {
            is ModelState.Downloading -> Text("Downloading… ${(s.progress * 100).toInt()}%", style = MaterialTheme.typography.titleSmall, color = Spartan.Holo)
            ModelState.Ready -> {
                Text("TRY IT (nothing is carried out)", style = MaterialTheme.typography.labelMedium, color = Spartan.Text)
                HudPanel(Modifier.fillMaxWidth().padding(vertical = 6.dp), accent = Spartan.Holo, contentPadding = 12.dp, cut = 8.dp) {
                    BasicTextField(
                        value = text, onValueChange = { text = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = Spartan.Text), cursorBrush = SolidColor(Spartan.Holo),
                        decorationBox = { inner -> if (text.isEmpty()) Text("My screen is too bright", style = MaterialTheme.typography.bodyLarge, color = Spartan.TextDim); inner() }
                    )
                }
                if (result.isNotEmpty()) Text(result, Modifier.padding(bottom = 6.dp), style = MaterialTheme.typography.bodyMedium, color = Spartan.Text)
                Row {
                    HoloButton("Try", Modifier.weight(1f), filled = true, enabled = text.isNotBlank()) { scope.launch { result = Brain.wouldDo(c, text) } }
                    Spacer(Modifier.padding(4.dp))
                    HoloButton("Remove", Modifier.weight(1f), accent = Spartan.Danger) { Brain.remove(c); result = "" }
                }
            }
            else -> {
                if (s is ModelState.Failed) Text(s.reason, Modifier.padding(bottom = 6.dp), style = MaterialTheme.typography.bodySmall, color = Spartan.Danger)
                HoloButton(if (s is ModelState.Failed) "Try again" else "Download (${Brain.MB} MB, once)", Modifier.fillMaxWidth(), filled = true) {
                    Brain.start(c)
                }
            }
        }
    }
}

/** The AI you can talk to without the internet: a big download, so it says so, can be paused, and carries on where it stopped. */
@Composable
private fun TalkPanel(c: Context) {
    val state by remember { Talk.state(c) }.collectAsState()
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var result by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var sure by remember { mutableStateOf(false) }
    HudPanel(title = "Offline conversation", accent = Spartan.Holo, trailing = if (state == ModelState.Ready) "ON THIS PHONE" else "") {
        Text(
            "Talk to Cortana or Chief with no internet: general questions, everyday advice, explanations, short texts, a chat. What you say stays on this phone. " +
                "It's much smaller than your online AI, so it is slower and gets facts wrong more often. It can't use the phone, send anything, or know news, prices or scores. " +
                "It only answers when there's no internet.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
        Spacer(Modifier.height(8.dp))
        val s = state
        when {
            !Talk.supported() -> Text("This phone's processor can't run it.", style = MaterialTheme.typography.bodySmall, color = Spartan.Danger)
            s is ModelState.Downloading -> {
                Text("Downloading… ${(s.progress * Talk.MB).toInt()} of ${Talk.MB} MB. Keep Spartan open.", style = MaterialTheme.typography.titleSmall, color = Spartan.Holo)
                Spacer(Modifier.height(6.dp))
                HoloButton("Pause", Modifier.fillMaxWidth()) { Talk.pause() }
            }
            s == ModelState.Ready -> {
                Text("ASK IT SOMETHING (works with the internet on, too)", style = MaterialTheme.typography.labelMedium, color = Spartan.Text)
                HudPanel(Modifier.fillMaxWidth().padding(vertical = 6.dp), accent = Spartan.Holo, contentPadding = 12.dp, cut = 8.dp) {
                    BasicTextField(
                        value = text, onValueChange = { text = it }, modifier = Modifier.fillMaxWidth(),
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = Spartan.Text), cursorBrush = SolidColor(Spartan.Holo),
                        decorationBox = { inner -> if (text.isEmpty()) Text("Explain what inflation is", style = MaterialTheme.typography.bodyLarge, color = Spartan.TextDim); inner() }
                    )
                }
                if (result.isNotEmpty()) Text(result, Modifier.padding(bottom = 6.dp), style = MaterialTheme.typography.bodyMedium, color = Spartan.Text)
                Row {
                    HoloButton(if (busy) "Thinking…" else "Ask", Modifier.weight(1f), filled = true, enabled = text.isNotBlank() && !busy) {
                        busy = true
                        result = if (Talk.tuned(c)) "" else "First time: I'm finding the fastest setting for this phone. This can take a minute or two."
                        scope.launch {
                            try { result = Talk.ask(c, false, emptyList(), text, tuneFirst = true)?.let { it.text + if (it.speed.isEmpty()) "" else "\n(${it.speed})" } ?: "It can't run on this phone." } finally { busy = false }
                        }
                    }
                    Spacer(Modifier.padding(4.dp))
                    HoloButton("Remove", Modifier.weight(1f), accent = Spartan.Danger, enabled = !busy) { scope.launch { Talk.remove(c); result = "" } }
                }
            }
            else -> {
                val had = remember(s) { Talk.fetchedMb(c) }
                if (s is ModelState.Failed) Text(s.reason, Modifier.padding(bottom = 6.dp), style = MaterialTheme.typography.bodySmall, color = Spartan.Danger)
                if (sure) Text("You're on mobile data. This will use up to ${Talk.MB - had} MB of it. Wi-Fi is better.", Modifier.padding(bottom = 6.dp), style = MaterialTheme.typography.bodySmall, color = Spartan.Danger)
                HoloButton(
                    when { sure -> "Use mobile data anyway"; had > 0 -> "Continue ($had of ${Talk.MB} MB done)"; else -> "Download (${Talk.MB} MB, once)" },
                    Modifier.fillMaxWidth(), filled = true, accent = if (sure) Spartan.Danger else Spartan.Holo
                ) { if (!sure && Talk.onMobileData(c)) sure = true else { sure = false; Talk.start(c) } }
                if (had > 0) { Spacer(Modifier.height(6.dp)); HoloButton("Delete what's downloaded", Modifier.fillMaxWidth(), accent = Spartan.Danger) { scope.launch { Talk.remove(c) } } }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text("Uses LFM2.5 1.2B by Liquid AI (LFM Open License v1.0) and llama.cpp (MIT).", style = MaterialTheme.typography.labelSmall, color = Spartan.TextDim)
    }
}
