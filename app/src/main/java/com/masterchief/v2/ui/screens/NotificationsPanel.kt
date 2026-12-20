package com.masterchief.v2.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.masterchief.v2.auto.AutoPrefs
import com.masterchief.v2.auto.NotifManager
import com.masterchief.v2.auto.NotificationTidy
import com.masterchief.v2.phone.Capability
import com.masterchief.v2.ui.components.HoloButton
import com.masterchief.v2.ui.components.HudPanel
import com.masterchief.v2.ui.components.Readout
import com.masterchief.v2.ui.theme.Spartan

/** The smart notification manager: on/off, limits, VIPs (learned and added), never-clear apps, noisy apps, digest. */
@Composable
fun NotificationsPanel() {
    val context = LocalContext.current
    val tick = rememberResumeTick()
    var change by remember { mutableIntStateOf(0) }
    fun changed() { change++ }
    val accent = Spartan.Visorgold
    val dim = MaterialTheme.typography.bodySmall

    val cleared = remember(tick, change) { NotifManager.clearedToday(context) }
    HudPanel(title = "Notifications", trailing = "$cleared CLEARED TODAY", accent = accent) {
        Text(
            "Spartan ranks every notification — critical, high, normal or low — from who it's from, what it says and what you " +
                "usually do with that app, and keeps the shade short by itself. Missed calls, bank and payment alerts, alarms, " +
                "reminders, scam warnings and your VIPs are never cleared. Everything cleared stays in the digest — ask " +
                "“what did you clear?”. Say “clear the rest” to keep only what matters.",
            style = dim, color = Spartan.TextDim
        )

        key(change) {
            Spacer(Modifier.height(8.dp))
            AutoToggle("Notification manager", "Master switch. Removes exact repeats and collects muted apps into the digest, plus everything below.", AutoPrefs.tidyOn(context)) {
                AutoPrefs.setTidyOn(context, it); changed()
            }
            AutoToggle("Clear by age & count", "Old and low-priority ones go first; when there are too many, the least important go until it's back under the limit. It keeps important ones even if that means staying over.", NotifManager.clearOn(context)) {
                NotifManager.setClearOn(context, it); changed()
            }
            AutoToggle("Bundle busy apps", "When an app piles up 4 or more unimportant notifications, they become one line. Messages from people are never bundled.", NotifManager.bundleOn(context)) {
                NotifManager.setBundleOn(context, it); changed()
            }
            AutoToggle("Point out noisy apps", "Once a week at most per app: “Temu sent 64 and you opened none — turn it off?”", NotifManager.adviseOn(context)) {
                NotifManager.setAdviseOn(context, it); changed()
            }
            AutoToggle(
                "Suggest reminders from messages",
                "When a message or email mentions a time (“meeting tomorrow at 3”), offers an Add reminder button. Uses the quick AI model.",
                AutoPrefs.smartReminders(context)
            ) { AutoPrefs.setSmartReminders(context, it); changed() }
        }

        // ---------------- status
        if (!Capability.NOTIFICATIONS.granted(context)) {
            Text("Needs notification access (Systems → Permissions & startup → Phone Access).", style = dim, color = Spartan.Visorgold)
        } else {
            val linked = remember(tick, change) { NotificationTidy.connected() }
            Readout("Listener", if (linked) "CONNECTED" else "NOT CONNECTED")
            if (linked) {
                val now = remember(tick, change) { NotificationTidy.listener?.let { runCatching { NotifManager.snapshot(it) }.getOrNull() }.orEmpty() }
                Readout("Showing now", "${now.size} · " + NotifManager.Level.entries.joinToString(" · ") { lv -> "${now.count { it.level == lv }} ${lv.label.lowercase()}" })
                Readout("Cleared all time", NotifManager.clearedTotal(context).toString())
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HoloButton("Clear the rest", Modifier.weight(1f), accent = accent) {
                        val r = NotificationTidy.clear(context.applicationContext, null, keepImportant = true)
                        android.widget.Toast.makeText(context, r.substringBefore(" Kept"), android.widget.Toast.LENGTH_LONG).show()
                        changed()
                    }
                    HoloButton("Tidy now", Modifier.weight(1f), accent = accent) {
                        val l = NotificationTidy.listener
                        val n = l?.let { NotifManager.sweep(it, ageRules = true) }?.size ?: 0
                        android.widget.Toast.makeText(context, if (n == 0) "Nothing needs clearing yet." else "Cleared $n.", android.widget.Toast.LENGTH_SHORT).show()
                        changed()
                    }
                }
            } else {
                Text("Android disconnected Spartan from your notifications (this happens on ColorOS after updates). Reconnect it:", style = dim, color = Spartan.Visorgold)
                Spacer(Modifier.height(4.dp))
                HoloButton("Reconnect", Modifier.fillMaxWidth(), accent = accent) {
                    NotificationTidy.ensureListener(context.applicationContext); changed()
                }
            }
        }

        // ---------------- limits
        Spacer(Modifier.height(12.dp))
        Text("LIMITS", style = MaterialTheme.typography.titleSmall, color = accent)
        Choice("Most notifications showing", listOf(10, 15, 25, 40), NotifManager.maxTotal(context), { "$it" }, change) { NotifManager.setMaxTotal(context, it); changed() }
        Choice("Most from one app", listOf(3, 5, 8, 12), NotifManager.maxPerApp(context), { "$it" }, change) { NotifManager.setMaxPerApp(context, it); changed() }
        Choice("Clear low priority after", listOf(1, 2, 3, 6), NotifManager.lowHours(context), { "${it}h" }, change) { NotifManager.setLowHours(context, it); changed() }
        Choice("Clear normal after", listOf(3, 6, 12, 24), NotifManager.normalHours(context), { "${it}h" }, change) { NotifManager.setNormalHours(context, it); changed() }
        Choice("Unopened messages from people to the digest after", listOf(12, 24, 48, 0), NotifManager.peopleHours(context), { if (it == 0) "Never" else "${it}h" }, change) {
            NotifManager.setPeopleHours(context, it); changed()
        }
        Text("One-time codes go after 15 minutes, and finished things (delivered, arrived, download complete) after 30. Nothing newer than 2 minutes is cleared, and age clearing waits while you're using the phone.", style = dim, color = Spartan.TextDim)

        // ---------------- VIPs
        Spacer(Modifier.height(12.dp))
        Text("VIPs — ALWAYS LET THROUGH", style = MaterialTheme.typography.titleSmall, color = accent)
        Text(
            "Spartan builds this list itself from your starred contacts and the people whose messages you always open, and " +
                "lets it fade when you stop talking. You can add anyone yourself here, or just say “always let Ada through”.",
            style = dim, color = Spartan.TextDim
        )
        var who by remember { mutableStateOf("") }
        Spacer(Modifier.height(6.dp))
        HudPanel(Modifier.fillMaxWidth(), accent = Spartan.TextDim, contentPadding = 10.dp, cut = 8.dp) {
            BasicTextField(
                value = who,
                onValueChange = { who = it },
                singleLine = true,
                textStyle = MaterialTheme.typography.labelMedium.copy(color = Spartan.Text),
                cursorBrush = SolidColor(accent),
                modifier = Modifier.fillMaxWidth(),
                decorationBox = { inner ->
                    if (who.isEmpty()) Text("A name as it shows in notifications, or an app", style = MaterialTheme.typography.labelMedium, color = Spartan.TextDim)
                    inner()
                }
            )
        }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HoloButton("Add person", Modifier.weight(1f), accent = accent, filled = who.isNotBlank()) {
                if (who.isNotBlank()) {
                    android.widget.Toast.makeText(context, NotifManager.vip(context, "add", who, isApp = false), android.widget.Toast.LENGTH_SHORT).show()
                    who = ""; changed()
                }
            }
            HoloButton("Add app", Modifier.weight(1f), accent = accent, filled = who.isNotBlank()) {
                if (who.isNotBlank()) {
                    android.widget.Toast.makeText(context, NotifManager.vip(context, "add", who, isApp = true), android.widget.Toast.LENGTH_SHORT).show()
                    who = ""; changed()
                }
            }
        }
        val manual = remember(tick, change) { NotifManager.manualLabels(context) }
        val learned = remember(tick, change) { runCatching { NotifManager.learnedVips(context) }.getOrDefault(emptyList()).filter { (n, _) -> manual.none { it.second.equals(n, true) } } }
        Spacer(Modifier.height(6.dp))
        Text("ADDED BY YOU", style = MaterialTheme.typography.labelMedium, color = Spartan.Text)
        if (manual.isEmpty()) Text("None yet.", style = dim, color = Spartan.TextDim)
        manual.forEach { (entry, label) ->
            ListRow("★ $label", "Remove") { NotifManager.removeVipEntry(context, entry); changed() }
        }
        Spacer(Modifier.height(6.dp))
        Text("LEARNED BY SPARTAN", style = MaterialTheme.typography.labelMedium, color = Spartan.Text)
        if (learned.isEmpty()) Text("None yet — it learns as you open messages over the next days. Star contacts in your phone to add them now.", style = dim, color = Spartan.TextDim)
        learned.forEach { (name, from) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("☆ $name · $from", Modifier.weight(1f), style = dim, color = Spartan.Text)
                HoloButton("Keep", accent = accent) { NotifManager.vip(context, "add", name, isApp = false); changed() }
                Spacer(Modifier.width(6.dp))
                HoloButton("✕", accent = Spartan.TextDim) { NotifManager.forgetLearned(context, name); changed() }
            }
            Spacer(Modifier.height(4.dp))
        }
        val blocked = remember(tick, change) { NotifManager.blocked(context).toList().sorted() }
        if (blocked.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text("ALWAYS LOW PRIORITY", style = MaterialTheme.typography.labelMedium, color = Spartan.Text)
            blocked.forEach { b -> ListRow(b.replaceFirstChar { it.titlecase() }, "Remove") { NotifManager.unblock(context, b); changed() } }
        }

        // ---------------- never clear / muted
        Spacer(Modifier.height(12.dp))
        Text("APPS", style = MaterialTheme.typography.titleSmall, color = accent)
        var appName by remember { mutableStateOf("") }
        HudPanel(Modifier.fillMaxWidth(), accent = Spartan.TextDim, contentPadding = 10.dp, cut = 8.dp) {
            BasicTextField(
                value = appName,
                onValueChange = { appName = it },
                singleLine = true,
                textStyle = MaterialTheme.typography.labelMedium.copy(color = Spartan.Text),
                cursorBrush = SolidColor(accent),
                modifier = Modifier.fillMaxWidth(),
                decorationBox = { inner ->
                    if (appName.isEmpty()) Text("App name", style = MaterialTheme.typography.labelMedium, color = Spartan.TextDim)
                    inner()
                }
            )
        }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HoloButton("Never clear", Modifier.weight(1f), accent = accent, filled = appName.isNotBlank()) {
                if (appName.isNotBlank()) {
                    android.widget.Toast.makeText(context, NotifManager.keepApp(context, appName, true), android.widget.Toast.LENGTH_SHORT).show()
                    appName = ""; changed()
                }
            }
            HoloButton("Mute to digest", Modifier.weight(1f), accent = accent, filled = appName.isNotBlank()) {
                if (appName.isNotBlank()) {
                    android.widget.Toast.makeText(context, NotificationTidy.mute(context, appName, true), android.widget.Toast.LENGTH_SHORT).show()
                    appName = ""; changed()
                }
            }
        }
        val keep = remember(tick, change) { NotifManager.keepApps(context).map { it to NotifManager.appLabel(context, it) }.sortedBy { it.second } }
        val muted = remember(tick, change) { AutoPrefs.muted(context).map { it to NotifManager.appLabel(context, it) }.sortedBy { it.second } }
        Spacer(Modifier.height(6.dp))
        Text("NEVER CLEARED", style = MaterialTheme.typography.labelMedium, color = Spartan.Text)
        if (keep.isEmpty()) Text("None.", style = dim, color = Spartan.TextDim)
        keep.forEach { (pkg, label) -> ListRow(label, "Remove") { NotifManager.setKeepApps(context, NotifManager.keepApps(context) - pkg); changed() } }
        Spacer(Modifier.height(6.dp))
        Text("MUTED INTO THE DIGEST", style = MaterialTheme.typography.labelMedium, color = Spartan.Text)
        if (muted.isEmpty()) Text("None.", style = dim, color = Spartan.TextDim)
        muted.forEach { (pkg, label) -> ListRow(label, "Unmute") { AutoPrefs.setMuted(context, AutoPrefs.muted(context) - pkg); changed() } }

        val noisy = remember(tick, change) { runCatching { NotifManager.noisy(context) }.getOrDefault(emptyList()) }
        if (noisy.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text("NOISY THIS WEEK — NEVER OPENED", style = MaterialTheme.typography.labelMedium, color = Spartan.Text)
            noisy.take(6).forEach { (pkg, label, sent) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("$label · $sent sent", Modifier.weight(1f), style = dim, color = Spartan.Text)
                    HoloButton("Turn off", accent = accent) {
                        runCatching {
                            context.startActivity(
                                android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, pkg)
                                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }
                    Spacer(Modifier.width(6.dp))
                    HoloButton("Mute", accent = Spartan.TextDim) { AutoPrefs.setMuted(context, AutoPrefs.muted(context) + pkg); changed() }
                }
                Spacer(Modifier.height(4.dp))
            }
        }

        // ---------------- digest
        Spacer(Modifier.height(12.dp))
        Text("DIGEST — LAST 24 HOURS", style = MaterialTheme.typography.titleSmall, color = accent)
        val digest = remember(tick, change) { NotificationTidy.digest(context, 24) }
        Text(digest.ifBlank { "Nothing quieted or cleared yet." }, style = dim, color = if (digest.isBlank()) Spartan.TextDim else Spartan.Text)
    }
}

@Composable
private fun <T> Choice(title: String, options: List<T>, current: T, label: (T) -> String, change: Int, onPick: (T) -> Unit) {
    key(change) {
        Spacer(Modifier.height(4.dp))
        Text(title.uppercase(), style = MaterialTheme.typography.labelMedium, color = Spartan.Text)
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEach { o -> HoloButton(label(o), Modifier.weight(1f), accent = Spartan.Visorgold, filled = o == current) { onPick(o) } }
        }
    }
}

@Composable
private fun ListRow(text: String, action: String, onAction: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Spartan.Text)
        Spacer(Modifier.width(6.dp))
        HoloButton(action, accent = Spartan.TextDim) { onAction() }
    }
    Spacer(Modifier.height(4.dp))
}
