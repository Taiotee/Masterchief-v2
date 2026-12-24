package com.masterchief.v2.actions

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.masterchief.v2.MainActivity
import com.masterchief.v2.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/**
 * "Ask first": anything that speaks for the user (sending an email, replying to a
 * message) is queued here as a draft and only runs when the user taps Send.
 */
object Approvals {

    enum class State { WAITING, RUNNING, DONE, FAILED, CANCELLED }

    data class Action(
        val id: Long,
        val icon: String,          // short label, e.g. EMAIL, WHATSAPP
        val title: String,         // "Reply to Ada — Re: Invoice"
        val body: String,          // the exact text that will be sent
        val run: suspend () -> String,
        val state: State = State.WAITING,
        val result: String? = null,
    )

    private val ids = AtomicLong(1)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _items = MutableStateFlow<List<Action>>(emptyList())
    val items: StateFlow<List<Action>> = _items.asStateFlow()

    /** Called with each finished action's outcome (the conversation shows it). */
    var onFinished: ((Action) -> Unit)? = null

    fun request(context: Context, icon: String, title: String, body: String, run: suspend () -> String): Long {
        val id = ids.getAndIncrement()
        _items.update { it + Action(id, icon, title, body, run) }
        runCatching { com.masterchief.v2.SpartanApp.instance.sounds.play(com.masterchief.v2.sound.Sfx.APPROVE) }
        notify(context.applicationContext, id, title, body)
        return id
    }

    fun approve(context: Context, id: Long) {
        val a = claim(context, id) ?: return
        scope.launch {
            perform(a)
            _items.value.firstOrNull { it.id == id }?.let { onFinished?.invoke(it) }
        }
    }

    /** Approved in the user's own words ([com.masterchief.v2.messages.MessageGate]): does it now and returns how it went. */
    suspend fun approveNow(context: Context, id: Long): Pair<String, Boolean> {
        val a = claim(context, id) ?: return "That one isn't waiting any more." to false
        // finished in this object's own scope, so ending the conversation can't cut a send in half
        return scope.async { perform(a) }.await()
    }

    private fun claim(context: Context, id: Long): Action? {
        val a = _items.value.firstOrNull { it.id == id && it.state == State.WAITING } ?: return null
        set(id) { it.copy(state = State.RUNNING) }
        cancelNotice(context, id)
        return a
    }

    private suspend fun perform(a: Action): Pair<String, Boolean> {
        val id = a.id
        val out = runCatching { a.run() }.getOrElse { "Failed: ${it.message}" }
        val ok = !(out.startsWith("Not sent") || out.startsWith("Failed") || out.startsWith("Couldn't"))
        set(id) { it.copy(state = if (ok) State.DONE else State.FAILED, result = out) }
        runCatching {
            com.masterchief.v2.SpartanApp.instance.sounds.play(
                when {
                    !ok -> com.masterchief.v2.sound.Sfx.ERROR
                    a.icon == "DELETE" -> com.masterchief.v2.sound.Sfx.CLEAN
                    else -> com.masterchief.v2.sound.Sfx.SENT
                }
            )
        }
        if (ok) scope.launch { delay(6000); _items.update { list -> list.filterNot { it.id == id } } }
        return out to ok
    }

    fun cancel(context: Context, id: Long) {
        cancelNotice(context, id)
        _items.update { list -> list.filterNot { it.id == id } }
    }

    fun dismiss(id: Long) = _items.update { list -> list.filterNot { it.id == id } }

    private fun set(id: Long, f: (Action) -> Action) = _items.update { list -> list.map { if (it.id == id) f(it) else it } }

    // ---- a heads-up notification so a draft made by voice (outside the app) isn't missed ----

    private const val CHANNEL = "spartan_approvals"

    private fun notify(context: Context, id: Long, title: String, body: String) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = context.getSystemService(NotificationManager::class.java)
        val ch = com.masterchief.v2.sound.Tones.channel(context, CHANNEL, "Approvals (ask first)", NotificationManager.IMPORTANCE_HIGH, com.masterchief.v2.sound.Sfx.APPROVE)
        val open = PendingIntent.getActivity(
            context, id.toInt(),
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        nm.notify(
            NOTICE_BASE + id.toInt(),
            NotificationCompat.Builder(context, ch)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle("Approve: $title")
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
        )
    }

    private fun cancelNotice(context: Context, id: Long) {
        context.getSystemService(NotificationManager::class.java).cancel(NOTICE_BASE + id.toInt())
    }

    private const val NOTICE_BASE = 7000
}
