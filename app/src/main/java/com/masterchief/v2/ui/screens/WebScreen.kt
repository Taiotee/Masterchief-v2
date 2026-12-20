package com.masterchief.v2.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.masterchief.v2.ai.ApiSwitch
import com.masterchief.v2.ui.components.HoloButton
import com.masterchief.v2.ui.components.HudPanel
import com.masterchief.v2.ui.theme.Spartan
import com.masterchief.v2.web.Attachment
import com.masterchief.v2.web.Source
import com.masterchief.v2.web.Web
import com.masterchief.v2.web.WebAsk
import com.masterchief.v2.web.WebEntry
import kotlinx.coroutines.launch

/** Web: ask anything and get a full, sourced answer from the live internet — with files if you like. */
@Composable
fun WebScreen() {
    val thread by WebAsk.thread.collectAsState()
    val busy by WebAsk.busy.collectAsState()
    val list = rememberLazyListState()
    LaunchedEffect(thread.size, busy) { if (thread.isNotEmpty()) list.animateScrollToItem(thread.size - 1) }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("WEB INTEL", style = MaterialTheme.typography.headlineMedium, color = Spartan.Text)
                Text("LIVE ANSWERS FROM THE INTERNET · WITH SOURCES", style = MaterialTheme.typography.labelSmall, color = Spartan.Holo)
            }
            if (thread.isNotEmpty()) HoloButton("New", accent = Spartan.TextDim, enabled = !busy) { WebAsk.clear() }
        }
        OffNotice()
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (thread.isEmpty()) item { Welcome() }
            itemsIndexed(thread) { i, e -> EntryView(e, working = busy && i == thread.lastIndex) }
            item { Spacer(Modifier.height(4.dp)) }
        }
        AskBar(busy, "Ask anything — news, prices, research, how-tos…")
    }
}

/** Command center: ask a question and get an online answer right there. */
@Composable
fun CommandAsk(onOpenWeb: () -> Unit) {
    val thread by WebAsk.thread.collectAsState()
    val busy by WebAsk.busy.collectAsState()
    HudPanel(title = "Ask anything", trailing = "ONLINE", accent = Spartan.Holo) {
        Text(
            "Live answers from the internet, with sources. Attach a file to ask about it.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
        OffNotice()
        Spacer(Modifier.height(8.dp))
        AskBar(busy, "What do you want to know?", compact = true)
        thread.lastOrNull()?.let { last ->
            Spacer(Modifier.height(10.dp))
            EntryView(last, working = busy, maxLines = 18)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HoloButton("Continue in Web", Modifier.weight(1f), filled = true, onClick = onOpenWeb)
                HoloButton("Clear", accent = Spartan.TextDim, enabled = !busy) { WebAsk.clear() }
            }
        }
    }
}

@Composable
private fun OffNotice() {
    val sw by ApiSwitch.state.collectAsState()
    if (sw[ApiSwitch.Api.WEB] == false) {
        Text(
            "⚠ Web search is switched off — turn it on in Systems → AI & memory → Connections.",
            style = MaterialTheme.typography.labelMedium, color = Spartan.Visorgold, modifier = Modifier.padding(vertical = 4.dp)
        )
    }
}

@Composable
private fun Welcome() {
    Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "// UPLINK OPEN — ask a question and Spartan searches the internet, reads the best sources and writes you a full answer, " +
                "with the sources listed so you can check them. Ask follow-ups and it keeps the thread. Tap + to attach a document, PDF or photo.",
            style = MaterialTheme.typography.labelMedium, color = Spartan.Holo.copy(alpha = 0.75f)
        )
        Text(
            "With a Gemini key, answers use Google Search through Gemini. Without one, Spartan searches the web itself and your own AI model writes the answer.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
        listOf(
            "What are today's top world news stories?",
            "Compare the newest mid-range Android phones",
            "Explain how interest rates affect crypto prices",
            "What's the latest on renewable energy breakthroughs?",
        ).forEach { s ->
            HudPanel(Modifier.fillMaxWidth().clickable { WebAsk.ask(s) }, accent = Spartan.TextDim, contentPadding = 10.dp, cut = 8.dp) {
                Text("▸ $s", style = MaterialTheme.typography.bodyMedium, color = Spartan.Text)
            }
        }
    }
}

@Composable
private fun EntryView(e: WebEntry, working: Boolean, maxLines: Int = Int.MAX_VALUE) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            HudPanel(Modifier.widthIn(max = 320.dp), accent = Spartan.Visorgold, title = "You", contentPadding = 12.dp, cut = 10.dp) {
                Text(e.question, style = MaterialTheme.typography.bodyLarge, color = Spartan.Text)
                e.files.forEach { Text("📎 $it", style = MaterialTheme.typography.labelMedium, color = Spartan.Visorgold) }
            }
        }
        when {
            e.answer != null -> HudPanel(Modifier.fillMaxWidth(), accent = Spartan.Holo, title = "Web intel", trailing = e.via.uppercase(), contentPadding = 12.dp, cut = 10.dp) {
                SelectionContainer {
                    Text(rich(e.answer), style = MaterialTheme.typography.bodyLarge, color = Spartan.Text, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
                }
                if (e.sources.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Sources(e.sources)
                }
            }
            e.error != null -> HudPanel(Modifier.fillMaxWidth(), accent = Spartan.Danger, title = "Uplink failed", contentPadding = 12.dp, cut = 10.dp) {
                Text(e.error, style = MaterialTheme.typography.bodyMedium, color = Spartan.Text)
                Spacer(Modifier.height(8.dp))
                HoloButton("Try again", accent = Spartan.Danger) { WebAsk.ask(e.question) }
            }
            working -> Searching()
        }
    }
}

@Composable
private fun Sources(sources: List<Source>) {
    val context = LocalContext.current
    Text("SOURCES", style = MaterialTheme.typography.labelSmall, color = Spartan.HoloViolet)
    sources.take(10).forEachIndexed { i, s ->
        Row(
            Modifier.fillMaxWidth().clickable {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(s.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }.padding(vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("[${i + 1}]", style = MaterialTheme.typography.labelMedium, color = Spartan.HoloViolet, modifier = Modifier.width(34.dp))
            Column(Modifier.weight(1f)) {
                Text(s.title, style = MaterialTheme.typography.bodySmall, color = Spartan.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(Web.hostOf(s.url), style = MaterialTheme.typography.labelSmall, color = Spartan.TextDim, maxLines = 1)
            }
        }
    }
}

@Composable
private fun Searching() {
    val t = rememberInfiniteTransition(label = "search")
    Row(Modifier.padding(start = 6.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        repeat(3) { i ->
            val a by t.animateFloat(0.2f, 1f, infiniteRepeatable(tween(500, delayMillis = i * 160), RepeatMode.Reverse), label = "d$i")
            Box(Modifier.size(10.dp).alpha(a).drawBehind { drawRect(Spartan.Holo) })
        }
        Spacer(Modifier.width(6.dp))
        Text("SEARCHING THE WEB…", style = MaterialTheme.typography.labelMedium, color = Spartan.Holo)
        Spacer(Modifier.width(8.dp))
        HoloButton("Stop", accent = Spartan.TextDim) { WebAsk.stop() }
    }
}

@Composable
private fun AskBar(busy: Boolean, hint: String, compact: Boolean = false) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var input by rememberSaveable { mutableStateOf("") }
    val files = remember { mutableStateListOf<Attachment>() }
    var note by remember { mutableStateOf<String?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        scope.launch {
            uris.take(5).forEach { u ->
                val a = WebAsk.attach(context, u)
                if (a != null) files += a else note = "Couldn't attach that file (too large or unreadable)."
            }
        }
    }
    fun send() {
        if (busy || (input.isBlank() && files.isEmpty())) return
        WebAsk.ask(input, files.toList())
        input = ""; files.clear(); note = null
    }
    Column(Modifier.fillMaxWidth().padding(vertical = if (compact) 0.dp else 10.dp)) {
        files.forEach { f ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 4.dp)) {
                Text("📎 ${f.name}", style = MaterialTheme.typography.labelMedium, color = Spartan.Visorgold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("✕", style = MaterialTheme.typography.titleMedium, color = Spartan.TextDim,
                    modifier = Modifier.clickable { files.remove(f); runCatching { f.file.delete() } }.padding(horizontal = 8.dp))
            }
        }
        note?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = Spartan.Danger) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            HoloButton("+", accent = Spartan.HoloViolet, enabled = !busy) { pick.launch(arrayOf("*/*")) }
            Spacer(Modifier.width(8.dp))
            HudPanel(Modifier.weight(1f), accent = Spartan.Holo, contentPadding = 12.dp, cut = 10.dp) {
                BasicTextField(
                    value = input, onValueChange = { input = it },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = Spartan.Text),
                    cursorBrush = SolidColor(Spartan.Holo),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 24.dp, max = 140.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { send() }),
                    decorationBox = { inner ->
                        if (input.isEmpty()) Text(if (files.isEmpty()) hint else "Ask about the file (or just send)…", style = MaterialTheme.typography.bodyLarge, color = Spartan.TextDim)
                        inner()
                    }
                )
            }
            Spacer(Modifier.width(8.dp))
            HoloButton("Ask", filled = true, enabled = !busy && (input.isNotBlank() || files.isNotEmpty())) { send() }
        }
    }
}

/** Light markdown: headings, bold, bullets. */
private fun rich(md: String): AnnotatedString = buildAnnotatedString {
    md.trim().lines().forEachIndexed { i, raw ->
        if (i > 0) append('\n')
        var line = raw
        val heading = Regex("^#{1,6}\\s+").find(line)
        if (heading != null) {
            withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = Spartan.Holo, fontSize = 17.sp)) { append(line.substring(heading.range.last + 1).replace("**", "")) }
            return@forEachIndexed
        }
        Regex("^(\\s*)[*-]\\s+").find(line)?.let { m -> append(m.groupValues[1] + "• "); line = line.substring(m.range.last + 1) }
        var bold = false
        line.split("**").forEachIndexed { j, part ->
            if (j > 0) bold = !bold
            if (bold) withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = Color.White)) { append(part) } else append(part)
        }
    }
}
