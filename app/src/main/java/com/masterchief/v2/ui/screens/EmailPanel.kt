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
    val accounts = settings.mailAccounts

    var adding by remember(accounts.isEmpty()) { mutableStateOf(accounts.isEmpty()) }
    var address by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var preset by remember { mutableStateOf(MailPreset.YAHOO) }
    var imap by remember { mutableStateOf(MailPreset.YAHOO.imap) }
    var smtp by remember { mutableStateOf(MailPreset.YAHOO.smtp) }
    var port by remember { mutableStateOf(MailPreset.YAHOO.smtpPort.toString()) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    HudPanel(title = "Email", trailing = if (accounts.isEmpty()) "OFFLINE" else "${accounts.size} LINKED", accent = Spartan.Holo) {
        if (accounts.isNotEmpty()) {
            Text(
                "Cortana reads and searches every linked inbox. Replies go out from the account the email arrived in; " +
                    "new emails from your primary unless you say otherwise (“send it from Gmail”). Nothing is sent until you have heard it and said yes, or tapped Send.",
                style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
            )
            Spacer(Modifier.height(10.dp))
            accounts.forEachIndexed { i, acc ->
                HudPanel(Modifier.fillMaxWidth(), accent = if (i == 0) Spartan.Ok else Spartan.TextDim, contentPadding = 10.dp, cut = 8.dp) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(acc.label.uppercase() + if (i == 0) " · PRIMARY" else "", style = MaterialTheme.typography.labelMedium, color = if (i == 0) Spartan.Ok else Spartan.TextDim)
                            Text(acc.address, style = MaterialTheme.typography.titleSmall, color = Spartan.Text)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (i != 0) HoloButton("Make primary", Modifier.weight(1f), accent = Spartan.Ok) {
                            scope.launch { repo.makePrimaryMail(acc.address); status = "${acc.address} is now primary" }
                        }
                        HoloButton("Remove", Modifier.weight(1f), accent = Spartan.Danger) {
                            scope.launch { repo.removeMail(acc.address); status = "Removed ${acc.address}" }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
            if (!adding) HoloButton("+ Add another account", Modifier.fillMaxWidth()) {
                adding = true; address = ""; password = ""; status = null
            }
        }
        if (adding) {
            Text(
                if (accounts.isEmpty()) "Connect your mailbox so Cortana can read your email and reply for you (always ask-first)."
                else "ADD ACCOUNT",
                style = if (accounts.isEmpty()) MaterialTheme.typography.bodySmall else MaterialTheme.typography.titleSmall,
                color = if (accounts.isEmpty()) Spartan.TextDim else Spartan.Holo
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
                if (accounts.isNotEmpty()) HoloButton("Cancel", Modifier.weight(1f), accent = Spartan.TextDim) { adding = false }
                HoloButton(if (busy) "Connecting…" else "Connect", Modifier.weight(1f), filled = true, enabled = !busy) {
                    val p = if (preset == MailPreset.CUSTOM) null else preset
                    val cfg = MailConfig(
                        address.trim(), password.replace(" ", "").trim(),
                        p?.imap ?: imap.trim(), p?.smtp ?: smtp.trim(), p?.smtpPort ?: (port.toIntOrNull() ?: 465)
                    )
                    if (!cfg.isSet) { status = "⚠ Fill in every field"; return@HoloButton }
                    busy = true; status = "Testing sign-in…"
                    scope.launch {
                        val problem = Mail.test(cfg)
                        busy = false
                        if (problem == null) {
                            repo.addMail(cfg); adding = false; password = ""; address = ""
                            status = "${cfg.address} connected ✓ — reading and sending both work"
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
