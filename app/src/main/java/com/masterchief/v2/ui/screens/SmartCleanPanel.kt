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
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.masterchief.v2.auto.SmartClean
import com.masterchief.v2.phone.Capability
import com.masterchief.v2.phone.PhoneData
import com.masterchief.v2.ui.components.HoloButton
import com.masterchief.v2.ui.components.HudPanel
import com.masterchief.v2.ui.components.Readout
import com.masterchief.v2.ui.theme.Spartan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Smart clean: what it clears by itself, the Spartan Bin (restore anything), and folders it must never touch. */
@Composable
fun SmartCleanPanel() {
    val context = LocalContext.current
    val app = context.applicationContext
    val accent = Spartan.HoloViolet
    val tick = rememberResumeTick()
    val st by SmartClean.status.collectAsState()
    var change by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    var on by remember { mutableStateOf(SmartClean.enabled(context)) }
    var result by remember { mutableStateOf("") }
    var showBin by remember { mutableStateOf(false) }
    var confirmEmpty by remember { mutableStateOf(false) }
    var folder by remember { mutableStateOf("") }
    LaunchedEffect(tick, change) { withContext(Dispatchers.IO) { SmartClean.refresh(app) } }
    val items = remember(tick, change, st.binCount, st.running) { SmartClean.bin(app) }
    val filesOn = remember(tick) { Capability.FILES.granted(context) }
    val fmt = remember { SimpleDateFormat("d MMM HH:mm", Locale.getDefault()) }

    HudPanel(
        title = "Smart Clean",
        trailing = if (st.running) "CLEANING" else if (st.binCount > 0) "BIN ${st.binCount}" else if (on) "ON" else "OFF",
        accent = accent,
    ) {
        Text(
            "Recognises useless files by itself and clears them — no questions. Certain junk is deleted; anything that's only " +
                "probably useless goes to the Spartan Bin for ${SmartClean.KEEP_DAYS} days so a mistake can always be undone. Photos are " +
                "checked on the phone (sharpness, picture fingerprint, text reading) — nothing is uploaded.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
        if (!filesOn) Text("Needs All files access (Phone Access).", style = MaterialTheme.typography.bodySmall, color = Spartan.Visorgold)
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("CLEAN BY ITSELF", style = MaterialTheme.typography.labelMedium, color = Spartan.Text)
                Text("About twice a day. The photo check waits for charging or 30%+ battery.", style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
            }
            Spacer(Modifier.width(10.dp))
            Switch(
                checked = on, onCheckedChange = { on = it; SmartClean.setEnabled(context, it) },
                colors = SwitchDefaults.colors(checkedTrackColor = accent.copy(alpha = 0.5f), checkedThumbColor = accent)
            )
        }
        Spacer(Modifier.height(6.dp))
        Readout("Last run", if (st.lastRun == 0L) "NOT YET" else fmt.format(Date(st.lastRun)))
        if (st.lastSummary.isNotBlank()) Text(st.lastSummary, style = MaterialTheme.typography.bodySmall, color = Spartan.Text)
        Readout("Cleared so far", "${st.totalDeleted} files · ${PhoneData.size(st.totalFreed)}")
        if (st.note.isNotBlank()) Text(st.note, style = MaterialTheme.typography.bodySmall, color = Spartan.Visorgold)
        Spacer(Modifier.height(6.dp))
        HoloButton(if (st.running) (st.step.ifBlank { "Cleaning…" }) else "Clean now", Modifier.fillMaxWidth(), accent = accent, enabled = !st.running && filesOn) {
            scope.launch { result = SmartClean.run(app, manual = true); change++ }
        }
        if (result.isNotBlank()) Text(result, style = MaterialTheme.typography.bodySmall, color = Spartan.Armor)

        // ---------------- what it recognises
        Spacer(Modifier.height(12.dp))
        Text("DELETED FOR GOOD", style = MaterialTheme.typography.titleSmall, color = accent)
        Text(
            "Gallery thumbnails · viewed WhatsApp statuses · installers (.apk) for apps you already have · unfinished downloads · empty folders. " +
                "(Exact duplicates are handled by Auto-remove duplicates above.)",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
        Spacer(Modifier.height(8.dp))
        Text("TO THE SPARTAN BIN (tap to switch a kind off)", style = MaterialTheme.typography.titleSmall, color = accent)
        androidx.compose.runtime.key(change) {
            SmartClean.Kind.entries.forEach { k ->
                val kOn = SmartClean.kindOn(context, k)
                Row(
                    Modifier.fillMaxWidth().clickable { SmartClean.setKind(context, k, !kOn); change++ }.padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(if (kOn) "◉" else "○", color = if (kOn) accent else Spartan.TextDim, style = MaterialTheme.typography.labelMedium)
                    Spacer(Modifier.width(8.dp))
                    Text(k.label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = if (kOn) Spartan.Text else Spartan.TextDim)
                    Text(if (kOn) "ON" else "OFF", style = MaterialTheme.typography.labelMedium, color = if (kOn) accent else Spartan.TextDim)
                }
            }
        }
        Text(
            "Never touched: your favourites, Documents, protected folders, and anything you've restored. If you restore 3 of one kind, " +
                "Spartan stops clearing that kind.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )

        // ---------------- bin
        Spacer(Modifier.height(12.dp))
        Text("SPARTAN BIN", style = MaterialTheme.typography.titleSmall, color = accent)
        Readout("In the bin", "${st.binCount} files · ${PhoneData.size(st.binBytes)}")
        Text("Each file is deleted for good ${SmartClean.KEEP_DAYS} days after it went in.", style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
        if (items.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HoloButton(if (showBin) "Hide list" else "Show list", Modifier.weight(1f), accent = accent) { showBin = !showBin }
                HoloButton("Restore all", Modifier.weight(1f), accent = Spartan.Armor) {
                    scope.launch { result = withContext(Dispatchers.IO) { SmartClean.restore(app, null) }; change++ }
                }
            }
            if (showBin) {
                Spacer(Modifier.height(6.dp))
                items.take(60).forEach { item ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(File(item.original).name, style = MaterialTheme.typography.labelMedium, color = Spartan.Text, maxLines = 1)
                            Text(
                                item.reason + " · " + PhoneData.size(item.size) + " · " + fmt.format(Date(item.time)),
                                style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim, maxLines = 2
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                        HoloButton("Restore", accent = Spartan.Armor) {
                            scope.launch { result = withContext(Dispatchers.IO) { SmartClean.restore(app, listOf(item.id)) }; change++ }
                        }
                    }
                }
                if (items.size > 60) Text("…and ${items.size - 60} more. Ask Cortana to restore by name or folder.", style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
            }
            Spacer(Modifier.height(6.dp))
            HoloButton(if (confirmEmpty) "Tap again to delete ${st.binCount} files for good" else "Empty bin now", Modifier.fillMaxWidth(), accent = Spartan.Danger) {
                if (!confirmEmpty) confirmEmpty = true
                else {
                    confirmEmpty = false
                    scope.launch { result = withContext(Dispatchers.IO) { SmartClean.emptyBin(app) }; change++ }
                }
            }
        }

        // ---------------- protected folders
        Spacer(Modifier.height(12.dp))
        Text("PROTECTED FOLDERS", style = MaterialTheme.typography.titleSmall, color = accent)
        val prot = remember(change, tick) { SmartClean.protectedFolders(context) }
        if (prot.isEmpty()) Text("None yet — Documents is always protected.", style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
        prot.forEach { f ->
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(f, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Spartan.Text)
                HoloButton("✕", accent = Spartan.TextDim) { SmartClean.protect(context, f, on = false); change++ }
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            HudPanel(Modifier.weight(1f), accent = Spartan.TextDim, contentPadding = 10.dp, cut = 8.dp) {
                BasicTextField(
                    value = folder,
                    onValueChange = { folder = it },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.labelMedium.copy(color = Spartan.Text),
                    cursorBrush = SolidColor(accent),
                    modifier = Modifier.fillMaxWidth(),
                    decorationBox = { inner ->
                        if (folder.isEmpty()) Text("e.g. DCIM/Camera or Family", style = MaterialTheme.typography.labelMedium, color = Spartan.TextDim)
                        inner()
                    }
                )
            }
            Spacer(Modifier.width(8.dp))
            HoloButton("Protect", accent = accent, enabled = folder.isNotBlank()) {
                val f = folder
                scope.launch {
                    result = withContext(Dispatchers.IO) { SmartClean.protect(app, f) }
                    folder = ""; change++
                }
            }
        }
    }
}
