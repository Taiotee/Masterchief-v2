package com.masterchief.v2.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.masterchief.v2.docs.DocIndex
import com.masterchief.v2.docs.IndexWorker
import com.masterchief.v2.phone.Capability
import com.masterchief.v2.ui.components.HoloButton
import com.masterchief.v2.ui.components.HudPanel
import com.masterchief.v2.ui.components.Readout
import com.masterchief.v2.ui.components.SegmentBar
import com.masterchief.v2.ui.theme.Spartan
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

@Composable
fun DocumentsPanel() {
    val context = LocalContext.current
    val tick = rememberResumeTick()
    val filesOn = remember(tick) { Capability.FILES.granted(context) }
    val st by DocIndex.status.collectAsState()
    var ocr by remember { mutableStateOf(DocIndex.ocrEnabled(context)) }
    val ph by com.masterchief.v2.docs.PhotoIndex.status.collectAsState()
    val dup by com.masterchief.v2.docs.Duplicates.status.collectAsState()
    var autoDup by remember { mutableStateOf(com.masterchief.v2.docs.Duplicates.autoEnabled(context)) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    LaunchedEffect(tick) {
        DocIndex.refreshStatus(context)
        com.masterchief.v2.docs.PhotoIndex.refresh(context)
        com.masterchief.v2.docs.Duplicates.refresh(context)
        if (filesOn) IndexWorker.kick(context)
    }

    HudPanel(title = "Documents & Photos", trailing = if (st.running || ph.running) "INDEXING" else "${st.indexed} DOCS · ${ph.indexed} PHOTOS", accent = Spartan.HoloViolet) {
        Text(
            "Ask for any file by name or by what's inside it — “pull up my tenancy agreement”, “what did the March bank statement say?”. " +
                "Cortana keeps a private index of your documents' text on the phone (refreshed in the background) so she can find them by content.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
        Spacer(Modifier.height(8.dp))
        if (!filesOn) {
            Text("Needs “All files” access — grant it in Phone Access above.", style = MaterialTheme.typography.labelMedium, color = Spartan.Visorgold)
            return@HudPanel
        }
        if (st.running || ph.running) {
            Readout("Reading documents", if (st.running) "${st.scanned} / ${st.total}" else "DONE")
            Spacer(Modifier.height(6.dp))
            SegmentBar(if (!st.running) 1f else if (st.total == 0) 0f else st.scanned.toFloat() / st.total, Modifier.fillMaxWidth(), Spartan.HoloViolet)
            Spacer(Modifier.height(4.dp))
            Text(st.current, style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim, maxLines = 1)
        } else {
            Readout("Documents indexed", st.indexed.toString())
            Readout("Last update", if (st.lastRun == 0L) "NEVER" else SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(Date(st.lastRun)))
            st.error?.let { Text("⚠ $it", style = MaterialTheme.typography.labelMedium, color = Spartan.Danger) }
            Spacer(Modifier.height(8.dp))
            HoloButton(if (st.lastRun == 0L) "Build index now" else "Index documents & photos now", Modifier.fillMaxWidth(), accent = Spartan.HoloViolet, filled = st.lastRun == 0L) {
                IndexWorker.kick(context.applicationContext, olderThanMs = 0)
            }
        }
        Spacer(Modifier.height(12.dp))
        Text("PHOTOS", style = MaterialTheme.typography.titleSmall, color = Spartan.HoloViolet)
        Text(
            "“Show me photos of my car from last year”, “find the photo of my passport”. Each photo is tagged on the phone " +
                "with what's in it, any text, when and where it was taken. About 900 photos per run, newest first.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
        Spacer(Modifier.height(6.dp))
        if (ph.running) {
            Readout("Tagging photos", "${ph.done} / ${ph.total}")
            Spacer(Modifier.height(6.dp))
            SegmentBar(if (ph.total == 0) 0f else ph.done.toFloat() / ph.total, Modifier.fillMaxWidth(), Spartan.HoloViolet)
        } else {
            Readout("Photos tagged", ph.indexed.toString())
            ph.error?.let { Text("⚠ $it", style = MaterialTheme.typography.labelMedium, color = Spartan.Danger) }
        }
        if (!Capability.PHOTO_PLACES.granted(context)) {
            Spacer(Modifier.height(4.dp))
            Text("Tip: grant “Photo places” in Phone Access to search by location.", style = MaterialTheme.typography.bodySmall, color = Spartan.Visorgold)
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("READ TEXT IN PICTURES", style = MaterialTheme.typography.labelMedium, color = Spartan.Text)
                Text(
                    "PDFs, Office files and the like are read in every folder, on the memory card and in what WhatsApp received. This adds screenshots, scans and pictures of documents in Download, Documents, Screenshots and WhatsApp Documents. " +
                        "Uses on-phone text recognition; the first run can take a while.",
                    style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
                )
            }
            Spacer(Modifier.width(10.dp))
            Switch(
                checked = ocr, onCheckedChange = { ocr = it; DocIndex.setOcr(context, it) },
                colors = SwitchDefaults.colors(checkedTrackColor = Spartan.HoloViolet.copy(alpha = 0.5f), checkedThumbColor = Spartan.HoloViolet)
            )
        }
        Spacer(Modifier.height(12.dp))
        Text("DUPLICATES", style = MaterialTheme.typography.titleSmall, color = Spartan.HoloViolet)
        Text(
            "Exact copies of photos, videos, music and documents are removed automatically, keeping the original " +
                "(Camera/Pictures/Documents before a “(1)” copy in Download or WhatsApp). Deletion is permanent; a list is kept here.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
        Spacer(Modifier.height(6.dp))
        if (dup.running) {
            Readout("Checking files", dup.scanned.toString())
        } else {
            Readout("Last clean-up", if (dup.lastRun == 0L) "NEVER" else SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(Date(dup.lastRun)) +
                " · ${dup.lastRemoved} removed")
            Readout("Freed so far", "${com.masterchief.v2.phone.PhoneData.size(dup.totalFreed)} · ${dup.totalRemoved} files")
            dup.error?.let { Text("⚠ $it", style = MaterialTheme.typography.labelMedium, color = Spartan.Danger) }
            Spacer(Modifier.height(6.dp))
            HoloButton("Remove duplicates now", Modifier.fillMaxWidth(), accent = Spartan.HoloViolet) {
                val app = context.applicationContext
                scope.launch {
                    val r = com.masterchief.v2.docs.Duplicates.clean(app, null, 1024)
                    android.widget.Toast.makeText(app, r.lineSequence().first(), android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text("TEST THE AUTO CLEAN-UP", style = MaterialTheme.typography.labelMedium, color = Spartan.Text)
        Text(
            "Makes a test folder (Download/SpartanOS clean-up test) with an original, two exact copies and a look-alike, runs the real " +
                "clean-up on it, checks only the two copies went, then deletes the test folder. Your own files aren't touched.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
        if (dup.testTime > 0L) {
            Text(
                SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(Date(dup.testTime)) + " · " + dup.testResult,
                style = MaterialTheme.typography.bodySmall,
                color = if (dup.testResult.startsWith("PASSED")) Spartan.Armor else Spartan.Danger
            )
        }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HoloButton("Test now", Modifier.weight(1f), accent = Spartan.HoloViolet, enabled = !dup.running) {
                val app = context.applicationContext
                scope.launch { com.masterchief.v2.docs.Duplicates.selfTest(app, "from Systems") }
            }
            HoloButton("Test in background", Modifier.weight(1f), accent = Spartan.HoloViolet, enabled = !dup.running) {
                com.masterchief.v2.auto.CleanupWorker.runTest(context.applicationContext)
                android.widget.Toast.makeText(context, "Background test queued — you'll get a notification with the result (usually within a minute).", android.widget.Toast.LENGTH_LONG).show()
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("AUTO-REMOVE DUPLICATES", style = MaterialTheme.typography.labelMedium, color = Spartan.Text)
                Text("Runs by itself about every 12 hours, and catches up when you open the app if the phone skipped it.", style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
                val (lastAuto, lastAutoResult) = remember(dup.lastRun, dup.running) { com.masterchief.v2.auto.CleanupWorker.lastAuto(context) }
                Text(
                    if (lastAuto == 0L) "Last automatic run: not yet" + (if (!com.masterchief.v2.phone.Capability.FILES.granted(context)) " — needs All files access (Phone Access)" else "")
                    else "Last automatic run: " + SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(Date(lastAuto)) + " · " + lastAutoResult,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (lastAuto == 0L || System.currentTimeMillis() - lastAuto > 26 * 3_600_000L) Spartan.Visorgold else Spartan.Armor
                )
            }
            Spacer(Modifier.width(10.dp))
            Switch(
                checked = autoDup, onCheckedChange = { autoDup = it; com.masterchief.v2.docs.Duplicates.setAuto(context, it) },
                colors = SwitchDefaults.colors(checkedTrackColor = Spartan.HoloViolet.copy(alpha = 0.5f), checkedThumbColor = Spartan.HoloViolet)
            )
        }
        Spacer(Modifier.height(12.dp))
        Text("STORAGE", style = MaterialTheme.typography.titleSmall, color = Spartan.HoloViolet)
        Readout("Space", com.masterchief.v2.auto.StorageAdvisor.summaryLine() + if (com.masterchief.v2.auto.StorageAdvisor.isLow()) " · LOW" else "")
        Text(
            "Ask “Cortana, free up space” for a plan: duplicates, old APKs and downloads, WhatsApp media, huge videos, app caches. " +
                "You get a warning when space runs low.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
        var report by remember { mutableStateOf("") }
        var analysing by remember { mutableStateOf(false) }
        Spacer(Modifier.height(6.dp))
        HoloButton(if (analysing) "Analysing…" else "Analyse storage", Modifier.fillMaxWidth(), accent = Spartan.HoloViolet, enabled = !analysing) {
            analysing = true
            val app = context.applicationContext
            scope.launch {
                report = runCatching { com.masterchief.v2.auto.StorageAdvisor.analyze(app) }.getOrElse { "⚠ ${it.message}" }
                analysing = false
            }
        }
        if (report.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(report.substringBefore("\n(clean_storage"), style = MaterialTheme.typography.bodySmall, color = Spartan.Text)
            Text("To clean, ask Cortana — e.g. “clean the APKs and WhatsApp sent media”.", style = MaterialTheme.typography.bodySmall, color = Spartan.Holo)
        }
        Spacer(Modifier.height(12.dp))
        CardPanel()
        Text(
            "Tip: in any app, Share → Spartan OS sends a file straight to Cortana to read.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.Holo
        )
    }
}
