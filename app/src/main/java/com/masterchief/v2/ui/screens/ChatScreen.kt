package com.masterchief.v2.ui.screens

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.masterchief.v2.ai.ChatMessage
import com.masterchief.v2.conversation.ChatUi
import com.masterchief.v2.conversation.Conversation
import com.masterchief.v2.conversation.Persona
import com.masterchief.v2.ui.components.CortanaHologram
import com.masterchief.v2.ui.components.HoloButton
import com.masterchief.v2.ui.components.HoloState
import com.masterchief.v2.ui.components.HudPanel
import com.masterchief.v2.ui.components.MotionTracker
import com.masterchief.v2.ui.components.PortraitImage
import com.masterchief.v2.data.PortraitOwner
import com.masterchief.v2.ui.theme.Spartan

@Composable
fun ChatScreen(
    persona: Persona,
    ui: ChatUi,
    onSend: (String) -> Unit,
    onClear: () -> Unit,
    listening: Boolean = false,
    partial: String = "",
    onMic: () -> Unit = {},
    draft: String? = null,
    onDraftTaken: () -> Unit = {},
) {
    val isCortana = persona == Persona.CORTANA
    val accent = if (isCortana) Spartan.Holo else Spartan.Armor
    val name = if (isCortana) "CORTANA" else "MASTER CHIEF"
    var input by rememberSaveable(persona) { mutableStateOf("") }
    var reviewing by rememberSaveable(persona) { mutableStateOf(false) }
    LaunchedEffect(draft) {
        if (draft != null) { input = draft; reviewing = true; onDraftTaken() }
    }
    val list = rememberLazyListState()
    var sure by remember(persona) { mutableStateOf(false) }
    LaunchedEffect(sure) { if (sure) { kotlinx.coroutines.delay(3000); sure = false } }
    val talking by com.masterchief.v2.voice.Talking.who.collectAsState()
    val micNow by com.masterchief.v2.voice.MicRoute.now.collectAsState()
    val pendingApprovals by com.masterchief.v2.actions.Approvals.items.collectAsState()
    LaunchedEffect(ui.messages.size, ui.busy, pendingApprovals.size) {
        val count = ui.messages.size + (if (ui.busy) 1 else 0) + 2
        list.animateScrollToItem(count - 1)
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
        // Header
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(72.dp), contentAlignment = Alignment.Center) {
                if (isCortana) CortanaHologram(ui.holo, Modifier.fillMaxSize())
                else MotionTracker(if (ui.busy) 3 else 0, Modifier.fillMaxSize())
                PortraitImage(if (isCortana) PortraitOwner.CORTANA else PortraitOwner.CHIEF, Modifier.size(52.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleLarge, color = accent)
                Text(
                    when {
                        listening -> "LISTENING…"
                        ui.busy -> if (isCortana) "PROCESSING…" else "PLANNING…"
                        ui.holo == HoloState.SPEAKING -> "TRANSMITTING"
                        isCortana -> "AI MIND // ONLINE"
                        else -> "OPERATOR // STANDING BY"
                    },
                    style = MaterialTheme.typography.labelSmall, color = Spartan.TextDim
                )
                NetLine(ui.busy)
            }
            if (ui.busy) HoloButton("■ Stop", accent = Spartan.Danger) { com.masterchief.v2.screen.Mission.stop() }
            else if (talking != null && input.isNotBlank()) HoloButton("■ Voice", accent = Spartan.Danger) { com.masterchief.v2.voice.Talking.hush() }
            // never while one of them talks: a tap meant to silence them must not empty the chat
            else if (ui.messages.isNotEmpty() && talking == null) HoloButton(if (sure) "Clear all?" else "Clear", accent = if (sure) Spartan.Danger else Spartan.TextDim) {
                if (sure) { sure = false; onClear() } else sure = true
            }
        }

        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            state = list,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Intro(isCortana, accent)
            }
            if (ui.messages.isEmpty()) item { Earlier(persona) }
            items(ui.messages) { m -> Bubble(m, accent, name) }
            if (ui.busy) item { Thinking(accent) }
            item { ApprovalCards() }
        }

        if (listening) {
            // Live transcript: see exactly what's being written as you speak.
            HudPanel(Modifier.fillMaxWidth().padding(top = 8.dp), accent = Spartan.Ok, title = "● Transcribing", contentPadding = 12.dp, cut = 10.dp) {
                Text(
                    if (partial.isBlank()) "Listening… speak now" + (if (micNow.isNotBlank()) "\nListening through: $micNow" else "") else partial,
                    style = MaterialTheme.typography.titleMedium, color = if (partial.isBlank()) Spartan.TextDim else Spartan.Text
                )
            }
        } else if (reviewing && input.isNotBlank()) {
            Text(
                "▲ CHECK WHAT I HEARD — edit if needed, then Send. Tap Mic again to re-record.",
                style = MaterialTheme.typography.labelMedium, color = Spartan.Visorgold,
                modifier = Modifier.padding(top = 8.dp)
            )
        }

        // Input
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            HudPanel(Modifier.weight(1f), accent = accent, contentPadding = 12.dp, cut = 10.dp) {
                BasicTextField(
                    value = input,
                    onValueChange = { input = it },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = Spartan.Text),
                    cursorBrush = SolidColor(accent),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 24.dp, max = 140.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { onSend(input); input = ""; reviewing = false }),
                    decorationBox = { inner ->
                        if (input.isEmpty()) {
                            Text(
                                if (isCortana) "Speak your mind, Spartan…" else "Give Master Chief an objective…",
                                style = MaterialTheme.typography.bodyLarge, color = Spartan.TextDim
                            )
                        }
                        inner()
                    }
                )
            }
            Spacer(Modifier.width(10.dp))
            if (input.isBlank() && talking != null) {
                // while either of them talks, this is where the thumb already is
                HoloButton("■ Stop", accent = Spartan.Danger, filled = true) { com.masterchief.v2.voice.Talking.hush() }
            } else if (input.isBlank()) {
                HoloButton(if (listening) "…" else "Mic", accent = if (listening) Spartan.Ok else accent, filled = true, enabled = !ui.busy && !listening, onClick = onMic)
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    HoloButton("Send", accent = accent, filled = true, enabled = !ui.busy) {
                        onSend(input); input = ""; reviewing = false
                    }
                    if (reviewing) HoloButton("Mic", accent = Spartan.TextDim, enabled = !ui.busy && !listening) {
                        input = ""; reviewing = false; onMic()
                    }
                }
            }
        }
    }
}

/** An empty chat: what was said before is still saved on the phone. */
@Composable
private fun Earlier(persona: Persona) {
    val conv = com.masterchief.v2.SpartanApp.instance.conversation
    var there by remember(persona) { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    LaunchedEffect(persona) { there = conv.hasPast(persona) }
    if (there) HoloButton("Show earlier messages", Modifier.fillMaxWidth(), accent = Spartan.TextDim) { scope.launch { conv.bringBack(persona) } }
}

@Composable
private fun Intro(isCortana: Boolean, accent: Color) {
    Text(
        if (isCortana)
            "// CHANNEL OPEN — type, or tap MIC and speak. Ask about your day, messages, emails or files. Every message is read to you and waits for your yes."
        else
            "// OPERATOR CHANNEL — Brief Master Chief with an objective. He can open apps, write messages and emails, and check they arrived. Every message is read to you first; messages, payments and deletions wait for your OK.",
        style = MaterialTheme.typography.labelMedium, color = accent.copy(alpha = 0.7f),
        modifier = Modifier.padding(vertical = 6.dp)
    )
}

@Composable
private fun Bubble(m: ChatMessage, accent: Color, name: String) {
    val isError = m.meta == Conversation.ERROR
    val isNote = m.meta == Conversation.NOTE
    val color = when {
        isError -> Spartan.Danger
        isNote -> Spartan.Ok
        m.fromUser -> Spartan.Visorgold
        else -> accent
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (m.fromUser) Arrangement.End else Arrangement.Start) {
        HudPanel(
            Modifier.widthIn(max = 320.dp),
            accent = color,
            title = when {
                isError -> "System alert"
                isNote -> "Mission log"
                m.fromUser -> "You"
                else -> name
            },
            trailing = if ((!m.fromUser && !isError && !isNote) || m.meta == Conversation.WRONG) m.meta else null,
            contentPadding = 12.dp,
            cut = 10.dp,
        ) {
            SelectionContainer {
                Text(m.text, style = MaterialTheme.typography.bodyLarge, color = Spartan.Text)
            }
            if (m.images.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                com.masterchief.v2.ui.components.PhotoStrip(m.images)
            }
            val panel = m.setting?.let { id -> SysPanel.entries.firstOrNull { it.name == id } }
            if (panel != null) {
                Spacer(Modifier.height(10.dp))
                HoloButton("Open ${panel.title} settings  ›", Modifier.fillMaxWidth(), accent = Spartan.Visorgold) {
                    SettingsJump.open(panel)
                }
            }
            val undo = m.undo
            if (undo != null) {
                val ctx = androidx.compose.ui.platform.LocalContext.current
                val scope = androidx.compose.runtime.rememberCoroutineScope()
                var undone by androidx.compose.runtime.saveable.rememberSaveable(undo) { androidx.compose.runtime.mutableStateOf(false) }
                Spacer(Modifier.height(10.dp))
                HoloButton(
                    if (undone) "Undone ✓" else "↶ Undo: ${com.masterchief.v2.ai.SettingsControl.labels(undo)}",
                    Modifier.fillMaxWidth(), accent = Spartan.TextDim, enabled = !undone,
                ) {
                    undone = true
                    scope.launch {
                        val r = com.masterchief.v2.ai.SettingsControl.undo(ctx.applicationContext, undo)
                        android.widget.Toast.makeText(ctx, "Put back — $r", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }
}

@Composable
private fun Thinking(accent: Color) {
    val t = rememberInfiniteTransition(label = "think")
    Row(Modifier.padding(start = 6.dp, top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        repeat(3) { i ->
            val a by t.animateFloat(0.2f, 1f, infiniteRepeatable(tween(500, delayMillis = i * 160), RepeatMode.Reverse), label = "d$i")
            Box(Modifier.size(10.dp).alpha(a)) {
                androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) { drawRect(accent) }
            }
        }
        Spacer(Modifier.height(10.dp))
    }
}
