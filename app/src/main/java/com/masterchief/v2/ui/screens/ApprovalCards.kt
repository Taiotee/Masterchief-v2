package com.masterchief.v2.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.masterchief.v2.actions.Approvals
import com.masterchief.v2.ui.components.HoloButton
import com.masterchief.v2.ui.components.HudPanel
import com.masterchief.v2.ui.theme.Spartan

/** "Ask first" cards: every message or email drafted for the user waits here for Send. */
@Composable
fun ApprovalCards(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val items by Approvals.items.collectAsState()
    if (items.isEmpty()) return
    val settings by com.masterchief.v2.SpartanApp.instance.settings.settings.collectAsState(initial = null)
    fun send(id: Long) {
        val activity = context as? androidx.fragment.app.FragmentActivity
        if (settings?.security?.approveWithBiometric != false && activity != null) {
            com.masterchief.v2.security.Biometrics.authenticate(
                activity, "Confirm", "Verify it's you to approve this",
                onOk = { Approvals.approve(context, id) },
                onFail = { msg -> android.widget.Toast.makeText(context, "Not sent: $msg", android.widget.Toast.LENGTH_SHORT).show() },
            )
        } else Approvals.approve(context, id)
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { a ->
            val accent = when (a.state) {
                Approvals.State.DONE -> Spartan.Ok
                Approvals.State.FAILED -> Spartan.Danger
                else -> Spartan.Visorgold
            }
            HudPanel(
                Modifier.fillMaxWidth(), accent = accent, title = "Approve · ${a.icon}",
                trailing = when (a.state) {
                    Approvals.State.WAITING -> "ASK FIRST"
                    Approvals.State.RUNNING -> "SENDING…"
                    Approvals.State.DONE -> "SENT"
                    Approvals.State.FAILED -> "FAILED"
                    Approvals.State.CANCELLED -> "CANCELLED"
                },
                contentPadding = 12.dp, cut = 10.dp,
            ) {
                Text(a.title, style = MaterialTheme.typography.titleSmall, color = Spartan.Text)
                Spacer(Modifier.height(6.dp))
                Column(Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState())) {
                    Text(a.body, style = MaterialTheme.typography.bodyMedium, color = Spartan.Text)
                }
                a.result?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(it, style = MaterialTheme.typography.labelMedium, color = accent)
                }
                Spacer(Modifier.height(10.dp))
                when (a.state) {
                    Approvals.State.WAITING -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        HoloButton("Cancel", Modifier.weight(1f), accent = Spartan.TextDim) { Approvals.cancel(context, a.id) }
                        HoloButton((if (settings?.security?.approveWithBiometric != false) "◉ " else "") + (when (a.icon) { "DELETE" -> "Delete"; "MOVE" -> "Go ahead"; else -> "Send" }), Modifier.weight(1f), accent = Spartan.Visorgold, filled = true) { send(a.id) }
                    }
                    Approvals.State.RUNNING -> Unit
                    else -> HoloButton("Dismiss", Modifier.fillMaxWidth(), accent = Spartan.TextDim) { Approvals.dismiss(a.id) }
                }
            }
        }
    }
}
