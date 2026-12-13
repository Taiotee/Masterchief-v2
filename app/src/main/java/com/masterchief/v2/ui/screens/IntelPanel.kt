package com.masterchief.v2.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.masterchief.v2.phone.Capability
import com.masterchief.v2.phone.NotificationStore
import com.masterchief.v2.phone.PhoneData
import com.masterchief.v2.ui.components.HoloButton
import com.masterchief.v2.ui.components.HudPanel
import com.masterchief.v2.ui.theme.Spartan
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Today at a glance: upcoming events and the latest notifications, read on the phone. */
@Composable
fun IntelPanel(onSetup: () -> Unit) {
    val context = LocalContext.current
    val tick = rememberResumeTick()
    val calendarOn = remember(tick) { Capability.CALENDAR.granted(context) }
    val notifOn = remember(tick) { Capability.NOTIFICATIONS.granted(context) }
    var events by remember { mutableStateOf<List<PhoneData.Event>>(emptyList()) }
    LaunchedEffect(tick, calendarOn) {
        NotificationStore.load(context)
        events = if (calendarOn) runCatching { PhoneData.events(context, 0, 2) }.getOrDefault(emptyList())
            .filter { it.end >= System.currentTimeMillis() }.take(4) else emptyList()
    }
    val notifs by NotificationStore.items.collectAsState()
    val recent = notifs.filterNot { it.removed }.take(4)

    HudPanel(title = "Intel", trailing = "TODAY", accent = Spartan.Visorgold) {
        if (!calendarOn && !notifOn) {
            Text(
                "No phone intel yet. Grant Phone Access so Cortana knows your schedule, messages and alerts.",
                style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
            )
            Spacer(Modifier.height(10.dp))
            HoloButton("Set up Phone Access", Modifier.fillMaxWidth(), accent = Spartan.Visorgold, onClick = onSetup)
            return@HudPanel
        }
        Text("SCHEDULE", style = MaterialTheme.typography.titleSmall, color = Spartan.Visorgold)
        Spacer(Modifier.height(4.dp))
        when {
            !calendarOn -> Line("—", "Calendar access off")
            events.isEmpty() -> Line("—", "Clear schedule for the next 48 hours")
            else -> events.forEach { e -> Line(whenLabel(e.begin, e.allDay), e.title) }
        }
        Spacer(Modifier.height(10.dp))
        Text("LATEST SIGNALS", style = MaterialTheme.typography.titleSmall, color = Spartan.Visorgold)
        Spacer(Modifier.height(4.dp))
        when {
            !notifOn -> Line("—", "Notification access off")
            recent.isEmpty() -> Line("—", "No notifications captured yet")
            else -> recent.forEach { n -> Line(n.app, listOf(n.title, n.text).filter { it.isNotBlank() }.joinToString(": ")) }
        }
    }
}

@Composable
private fun Line(tag: String, text: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(
            tag.uppercase(), Modifier.width(86.dp), style = MaterialTheme.typography.labelMedium,
            color = Spartan.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis
        )
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Spartan.Text, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

private fun whenLabel(ms: Long, allDay: Boolean): String {
    val c = Calendar.getInstance().apply { timeInMillis = ms }
    val today = Calendar.getInstance()
    val sameDay = c.get(Calendar.YEAR) == today.get(Calendar.YEAR) && c.get(Calendar.DAY_OF_YEAR) == today.get(Calendar.DAY_OF_YEAR)
    val day = if (sameDay) "" else SimpleDateFormat("EEE ", Locale.getDefault()).format(Date(ms))
    return if (allDay) (day.ifBlank { "Today " }).trim() else day + SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))
}
