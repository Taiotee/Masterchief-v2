package com.masterchief.v2.ui.screens

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.masterchief.v2.storage.CardRules
import com.masterchief.v2.storage.Keeper
import com.masterchief.v2.storage.MemoryCard
import com.masterchief.v2.ui.components.HoloButton
import com.masterchief.v2.ui.components.Readout
import com.masterchief.v2.ui.components.SegmentBar
import com.masterchief.v2.ui.theme.Spartan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The memory card: how full, tested or not, and moving things to it. Nothing starts without a second tap on what it would do. */
@Composable
internal fun CardPanel() {
    val c = LocalContext.current.applicationContext
    val tick = rememberResumeTick()
    val scope = rememberCoroutineScope()
    val accent = Spartan.HoloViolet
    val work by MemoryCard.work.collectAsState()
    var note by remember { mutableStateOf("") }
    var plan by remember { mutableStateOf<MemoryCard.Plan?>(null) }
    var looking by remember { mutableStateOf(false) }
    val card = remember(tick, work.running) { MemoryCard.card(c) }

    Text("MEMORY CARD", style = MaterialTheme.typography.titleSmall, color = accent)
    if (card == null) {
        Text("No memory card in the phone.", style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
        Spacer(Modifier.height(12.dp))
        return
    }
    Readout("Space", MemoryCard.line(c).orEmpty())
    val test = remember(tick, work.running, note) { MemoryCard.testLine(c, card) }
    Readout("Test", test.substringBefore(':').uppercase())
    if (test.startsWith("FAILED")) Text(test, style = MaterialTheme.typography.bodySmall, color = Spartan.Danger)
    if (work.running) {
        Text(work.title, style = MaterialTheme.typography.labelMedium, color = Spartan.Text)
        SegmentBar(work.part, Modifier.fillMaxWidth(), accent)
        Text(work.line, style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
        HoloButton("Stop", Modifier.fillMaxWidth(), accent = Spartan.Danger) { note = MemoryCard.stop() }
        Spacer(Modifier.height(12.dp))
        return
    }
    var on by remember { mutableStateOf(Keeper.on(c)) }
    AutoToggle("Look after my storage by itself", "At night on the charger it keeps a second copy of new photos, videos and documents on the card, tests the card, and makes room when the phone gets full: " +
        "what you'd miss least goes first, and trips, albums and papers that belong together stay together. Favourites and private papers never leave the phone.", on) { on = it; Keeper.setOn(c, it) }
    var line by remember { mutableStateOf("") }
    LaunchedEffect(tick, work.running, on, note) { line = withContext(Dispatchers.IO) { runCatching { Keeper.line(c) }.getOrDefault("") } }
    if (line.isNotBlank()) Text(line, style = MaterialTheme.typography.bodySmall, color = Spartan.Armor)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (on) HoloButton("Do it now", Modifier.weight(1f), accent = accent) { plan = null; note = Keeper.go(c, now = true) }
        HoloButton("Undo last move", Modifier.weight(1f), accent = Spartan.Armor) { plan = null; scope.launch { note = MemoryCard.undo(c) } }
    }
    Spacer(Modifier.height(8.dp))
    if (work.last.isNotBlank()) Text(work.last, style = MaterialTheme.typography.bodySmall, color = Spartan.Text)
    Text(
        "Fake cards show their full size but lose files. The test fills free space, reads it all back and clears it again; your files on the card aren't touched. " +
            "The quick check finds most fakes. The full test can take a night or more on the charger and goes on where it stopped; only after it can files be moved off the phone. Backing up is fine at any time.",
        style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
    )
    Spacer(Modifier.height(4.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        HoloButton("Quick check", Modifier.weight(1f), accent = accent) { plan = null; note = MemoryCard.test(c, 100) }
        HoloButton("Full test", Modifier.weight(1f), accent = accent) { plan = null; note = MemoryCard.test(c, 0) }
    }
    if (test.startsWith("Full test paused")) HoloButton("Clear the test", Modifier.fillMaxWidth(), accent = Spartan.TextDim) { note = MemoryCard.drop(c) }
    HoloButton("I've tested it on a computer", Modifier.fillMaxWidth(), accent = Spartan.TextDim) { note = MemoryCard.trust(c) }
    Spacer(Modifier.height(8.dp))

    val ready = plan
    if (ready != null) {
        Text(ready.way.doing.uppercase(), style = MaterialTheme.typography.labelMedium, color = Spartan.Text)
        Text(ready.body, style = MaterialTheme.typography.bodySmall, color = Spartan.Text)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HoloButton("Go ahead", Modifier.weight(1f), accent = accent, filled = true) { note = MemoryCard.start(c, ready); plan = null }
            HoloButton("Cancel", Modifier.weight(1f), accent = Spartan.TextDim) { plan = null; note = "" }
        }
    } else {
        fun look(way: MemoryCard.Way, kinds: Set<CardRules.Kind>, days: Int) {
            looking = true; note = ""
            scope.launch { try { val (p, why) = MemoryCard.plan(c, way, kinds, days); plan = p; if (p == null) note = why } finally { looking = false } }
        }
        val both = setOf(CardRules.Kind.PHOTOS, CardRules.Kind.VIDEOS)
        if (looking) Text("Looking…", style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
        HoloButton("Move videos older than 3 months", Modifier.fillMaxWidth(), accent = accent, enabled = !looking) { look(MemoryCard.Way.MOVE, setOf(CardRules.Kind.VIDEOS), 90) }
        HoloButton("Move photos older than 3 months", Modifier.fillMaxWidth(), accent = accent, enabled = !looking) { look(MemoryCard.Way.MOVE, setOf(CardRules.Kind.PHOTOS), 90) }
        HoloButton("Back up photos and videos", Modifier.fillMaxWidth(), accent = accent, enabled = !looking) { look(MemoryCard.Way.COPY, both, 0) }
        HoloButton("Eject or format (phone settings)", Modifier.fillMaxWidth(), accent = Spartan.TextDim) {
            runCatching { c.startActivity(Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
        Text("Or ask Cortana: “move my old downloads to the memory card”, “bring my videos back to the phone”.", style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
    }
    if (note.isNotBlank()) Text(note, style = MaterialTheme.typography.bodySmall, color = Spartan.Visorgold)
    Spacer(Modifier.height(12.dp))
}
