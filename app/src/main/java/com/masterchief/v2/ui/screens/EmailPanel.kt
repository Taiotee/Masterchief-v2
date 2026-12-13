package com.masterchief.v2.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.data.SpartanSettings
import com.masterchief.v2.email.Mail
import com.masterchief.v2.email.MailConfig
import com.masterchief.v2.email.MailPreset
import com.masterchief.v2.ui.components.HoloButton
import com.masterchief.v2.ui.components.HudPanel
import com.masterchief.v2.ui.theme.Spartan
import kotlinx.coroutines.launch

@Composable
fun EmailPanel(settings: SpartanSettings) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repo = SpartanApp.instance.settings
    val saved = settings.mail

    var editing by remember(saved.isSet) { mutableStateOf(!saved.isSet) }
    var address by remember { mutableStateOf(saved.address) }
    var password by remember { mutableStateOf("") }
    var preset by remember { mutableStateOf(if (saved.isSet) MailPreset.of(saved) else MailPreset.GMAIL) }
    var imap by remember { mutableStateOf(saved.imapHost) }
    var smtp by remember { mutableStateOf(saved.smtpHost) }
    var port by remember { mutableStateOf(saved.smtpPort.toString()) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    HudPanel(title = "Email", trailing = if (saved.isSet) "LINKED" else "OFFLINE", accent = Spartan.Holo) {
        if (saved.isSet && !editing) {
            Text(saved.address, style = MaterialTheme.typography.titleSmall, color = Spartan.Ok)
            Text(
                "Cortana can read, search and summarise your inbox, and draft emails and replies from this address. " +
                    "Nothing is sent until you tap Send on the approval card.",
                style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                HoloButton("Change", Modifier.weight(1f)) { editing = true; password = "" }
                HoloButton("Disconnect", Modifier.weight(1f), accent = Spartan.Danger) {
                    scope.launch { repo.clearMail(); status = "Disconnected" }
                }
            }
        } else {
            Text(
                "Connect your mailbox so Cortana can read your email and reply for you (always ask-first).",
                style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MailPreset.entries.forEach { p ->
                    HoloButton(p.label, Modifier.weight(1f), accent = Spartan.Holo, filled = preset == p) {
                        preset = p
                        if (p != MailPreset.CUSTOM) { imap = p.imap; smtp = p.smtp; port = p.smtpPort.toString() }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(preset.help, style = MaterialTheme.typography.bodySmall, color = Spartan.Visorgold)
            preset.helpUrl?.let { url ->
                Spacer(Modifier.height(6.dp))
                HoloButton("Open ${preset.label} app-password page", Modifier.fillMaxWidth(), accent = Spartan.Visorgold) {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }
            }
            Spacer(Modifier.height(10.dp))
            Field(address, "Email address", KeyboardType.Email) {
                address = it
                val guess = MailPreset.forAddress(it)
                if (guess != MailPreset.CUSTOM && guess != preset) {
                    preset = guess; imap = guess.imap; smtp = guess.smtp; port = guess.smtpPort.toString()
                }
            }
            Spacer(Modifier.height(8.dp))
            Field(password, "App password", KeyboardType.Password, secret = true) { password = it }
            if (preset == MailPreset.CUSTOM) {
                Spacer(Modifier.height(8.dp))
                Field(imap, "IMAP server (e.g. imap.example.com)", KeyboardType.Uri) { imap = it }
                Spacer(Modifier.height(8.dp))
                Row {
                    Column(Modifier.weight(1f)) { Field(smtp, "SMTP server", KeyboardType.Uri) { smtp = it } }
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.width(80.dp)) { Field(port, "Port", KeyboardType.Number) { port = it.filter(Char::isDigit).take(4) } }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (saved.isSet) HoloButton("Back", Modifier.weight(1f), accent = Spartan.TextDim) { editing = false }
                HoloButton(if (busy) "Connecting…" else "Connect", Modifier.weight(1f), filled = true, enabled = !busy) {
                    val p = if (preset == MailPreset.CUSTOM) null else preset
                    val cfg = MailConfig(
                        address.trim(), password.replace(" ", "").trim(),
                        p?.imap ?: imap.trim(), p?.smtp ?: smtp.trim(), p?.smtpPort ?: (port.toIntOrNull() ?: 465)
                    )
                    if (!cfg.isSet) { status = "Fill in every field"; return@HoloButton }
                    busy = true; status = "Testing sign-in…"
                    scope.launch {
                        val problem = Mail.test(cfg)
                        busy = false
                        if (problem == null) {
                            repo.setMail(cfg); editing = false; password = ""
                            status = "Connected ✓ — reading and sending both work"
                        } else status = "⚠ $problem"
                    }
                }
            }
        }
        status?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, style = MaterialTheme.typography.labelMedium, color = if (it.startsWith("⚠")) Spartan.Danger else Spartan.Ok)
        }

        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("IMPORTANT EMAIL ALERTS", style = MaterialTheme.typography.titleSmall, color = Spartan.Text)
                Text(
                    "Cortana checks each new email notification (Gmail, Outlook, Yahoo, OPPO Email…) and alerts you when one matters. " +
                        "Uses your Quick model; needs Notification access.",
                    style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
                )
            }
            Spacer(Modifier.width(10.dp))
            Switch(
                checked = settings.importantEmailAlerts,
                onCheckedChange = { on -> scope.launch { repo.setImportantEmailAlerts(on) } },
                colors = SwitchDefaults.colors(checkedTrackColor = Spartan.Holo.copy(alpha = 0.5f), checkedThumbColor = Spartan.Holo)
            )
        }
    }
}

@Composable
private fun Field(value: String, hint: String, type: KeyboardType, secret: Boolean = false, onChange: (String) -> Unit) {
    HudPanel(Modifier.fillMaxWidth(), accent = Spartan.TextDim, contentPadding = 10.dp, cut = 8.dp) {
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = MaterialTheme.typography.labelMedium.copy(color = Spartan.Text),
            cursorBrush = SolidColor(Spartan.Holo),
            keyboardOptions = KeyboardOptions(keyboardType = type),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            modifier = Modifier.fillMaxWidth(),
            decorationBox = { inner ->
                if (value.isEmpty()) Text(hint, style = MaterialTheme.typography.labelMedium, color = Spartan.TextDim)
                inner()
            }
        )
    }
}
