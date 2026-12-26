package com.masterchief.v2.ui.screens

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import com.masterchief.v2.memory.Learner
import com.masterchief.v2.memory.MemoryStore
import com.masterchief.v2.security.Biometrics
import com.masterchief.v2.ui.components.HoloButton
import com.masterchief.v2.ui.components.HudPanel
import com.masterchief.v2.ui.components.Readout
import com.masterchief.v2.ui.theme.Spartan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class MemView(val list: List<MemoryStore.Memory>, val total: Int, val chats: Int, val plays: Int)

@Composable
fun MemoryPanel() {
    val context = LocalContext.current
    val version by MemoryStore.version.collectAsState()
    var query by remember { mutableStateOf("") }
    var share by remember { mutableStateOf(com.masterchief.v2.conversation.Conversation.sharing(context)) }
    var learn by remember { mutableStateOf(Learner.enabled(context)) }
    var adding by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<Long?>(null) }
    var editText by remember { mutableStateOf("") }
    var showAll by remember { mutableStateOf(false) }

    val view by produceState(MemView(emptyList(), 0, 0, 0), version, query) {
        value = withContext(Dispatchers.IO) {
            val list = if (query.isBlank()) MemoryStore.all(context) else MemoryStore.search(context, query, 60)
            MemView(list, MemoryStore.count(context), MemoryStore.chatCount(context), MemoryStore.playCount(context))
        }
    }

    fun guarded(title: String, action: () -> Unit) {
        val a = context as? FragmentActivity
        if (a != null && Biometrics.problem(context) == null) Biometrics.authenticate(a, title, onOk = action,
            onFail = { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() })
        else action()
    }

    HudPanel(title = "Memory", trailing = "${view.total} THINGS KNOWN", accent = Spartan.Holo) {
        Text(
            "What Cortana remembers about you — learned from your conversations or told directly (“remember that…”). " +
                "Kept only on this phone. Tap a memory to correct it, ✕ to delete it.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("LEARN FROM CONVERSATIONS", style = MaterialTheme.typography.labelMedium, color = Spartan.Text)
                Text("Picks out lasting facts after each chat (uses your Quick model)", style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
            }
            Switch(
                checked = learn, onCheckedChange = { learn = it; Learner.setEnabled(context, it) },
                colors = SwitchDefaults.colors(checkedTrackColor = Spartan.Holo.copy(alpha = 0.5f), checkedThumbColor = Spartan.Holo)
            )
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("SHARE CHATS & WEB SEARCHES", style = MaterialTheme.typography.labelMedium, color = Spartan.Text)
                Text(
                    "Cortana and Chief each see your last few messages with the other (up to 6 hours old) and today's searches on the Web page, so you needn't repeat yourself. If they use different AI companies, " +
                        "both get to see them. Messages about passwords or codes are left out.",
                    style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
                )
            }
            Switch(
                checked = share, onCheckedChange = { share = it; com.masterchief.v2.conversation.Conversation.setSharing(context, it) },
                colors = SwitchDefaults.colors(checkedTrackColor = Spartan.Holo.copy(alpha = 0.5f), checkedThumbColor = Spartan.Holo)
            )
        }
        Spacer(Modifier.height(6.dp))
        Readout("Past messages kept", view.chats.toString())
        Readout("Songs logged", view.plays.toString())
        Spacer(Modifier.height(10.dp))

        InputLine(query, "Search memories…") { query = it }
        Spacer(Modifier.height(8.dp))
        val shown = if (showAll || query.isNotBlank()) view.list else view.list.take(12)
        if (shown.isEmpty()) {
            Text(
                if (query.isBlank()) "Nothing yet. Chat with Cortana, or add something below." else "No memory matches.",
                style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
            )
        }
        shown.forEach { m ->
            if (editing == m.id) {
                InputLine(editText, "Memory") { editText = it }
                Row(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HoloButton("Cancel", Modifier.weight(1f), accent = Spartan.TextDim) { editing = null }
                    HoloButton("Save", Modifier.weight(1f), filled = true) {
                        MemoryStore.update(context, m.id, editText); editing = null
                    }
                }
            } else {
                Row(
                    Modifier.fillMaxWidth().clickable { editing = m.id; editText = m.fact }.padding(vertical = 5.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(m.category.label.uppercase() + if (m.source == "learned") " · LEARNED" else "", style = MaterialTheme.typography.labelSmall, color = Spartan.Holo)
                        Text(m.fact, style = MaterialTheme.typography.bodyMedium, color = Spartan.Text)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text("✕", style = MaterialTheme.typography.titleMedium, color = Spartan.Danger,
                        modifier = Modifier.clickable { MemoryStore.delete(context, m.id) }.padding(6.dp))
                }
            }
        }
        if (query.isBlank() && view.list.size > 12) {
            HoloButton(if (showAll) "Show fewer" else "Show all ${view.list.size}", Modifier.fillMaxWidth(), accent = Spartan.TextDim) { showAll = !showAll }
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { InputLine(adding, "Add: e.g. My sister Ada's birthday is 12 May") { adding = it } }
            Spacer(Modifier.width(8.dp))
            HoloButton("Add", filled = true, enabled = adding.isNotBlank()) {
                MemoryStore.add(context, MemoryStore.Category.OTHER, adding.take(40), adding, "told"); adding = ""
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HoloButton("Erase memories", Modifier.weight(1f), accent = Spartan.Danger) {
                guarded("Erase everything Cortana remembers") { MemoryStore.eraseAll(context) }
            }
            HoloButton("Erase chat history", Modifier.weight(1f), accent = Spartan.Danger) {
                guarded("Erase all past conversations") {
                    MemoryStore.eraseChats(context)
                    // the open chats too, or they would still go to the AI until the next start
                    com.masterchief.v2.conversation.Persona.entries.forEach { com.masterchief.v2.SpartanApp.instance.conversation.clear(it) }
                }
            }
        }
    }
}

@Composable
private fun InputLine(value: String, hint: String, onChange: (String) -> Unit) {
    HudPanel(Modifier.fillMaxWidth(), accent = Spartan.TextDim, contentPadding = 10.dp, cut = 8.dp) {
        BasicTextField(
            value = value, onValueChange = onChange,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = Spartan.Text),
            cursorBrush = SolidColor(Spartan.Holo),
            modifier = Modifier.fillMaxWidth(),
            decorationBox = { inner ->
                if (value.isEmpty()) Text(hint, style = MaterialTheme.typography.bodyMedium, color = Spartan.TextDim)
                inner()
            }
        )
    }
}
