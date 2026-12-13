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

@Composable
fun DocumentsPanel() {
    val context = LocalContext.current
    val tick = rememberResumeTick()
    val filesOn = remember(tick) { Capability.FILES.granted(context) }
    val st by DocIndex.status.collectAsState()
    var ocr by remember { mutableStateOf(DocIndex.ocrEnabled(context)) }
    val ph by com.masterchief.v2.docs.PhotoIndex.status.collectAsState()
    LaunchedEffect(tick) {
        DocIndex.refreshStatus(context)
        com.masterchief.v2.docs.PhotoIndex.refresh(context)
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
                    "Screenshots, scans and pictures of documents in Download, Documents, Screenshots and WhatsApp Documents. " +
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
        Spacer(Modifier.height(8.dp))
        Text(
            "Tip: in any app, Share → Spartan OS sends a file straight to Cortana to read.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.Holo
        )
    }
}
