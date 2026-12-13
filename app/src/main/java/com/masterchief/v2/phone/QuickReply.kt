package com.masterchief.v2.phone

import android.app.Notification
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import java.util.concurrent.ConcurrentHashMap

/**
 * Replies through a notification's own reply box — the same way a smartwatch does.
 * Works for WhatsApp, Messages, Telegram, Signal, Instagram DMs and most chat apps,
 * without opening the app.
 */
object QuickReply {

    private data class Live(val action: Notification.Action, val app: String, val title: String)

    private val live = ConcurrentHashMap<String, Live>()

    /** Short id the AI uses to name a notification. */
    fun ref(key: String): String = Integer.toHexString(key.hashCode())

    @Suppress("DEPRECATION")
    fun replyAction(n: Notification): Notification.Action? {
        fun ok(a: Notification.Action) = a.remoteInputs?.any { it.allowFreeFormInput } == true && a.actionIntent != null
        n.actions?.firstOrNull(::ok)?.let { return it }
        return runCatching { Notification.WearableExtender(n).actions.firstOrNull(::ok) }.getOrNull()
    }

    fun track(key: String, n: Notification, app: String, title: String): Boolean {
        val a = replyAction(n)
        if (a == null) live.remove(ref(key)) else live[ref(key)] = Live(a, app, title)
        return a != null
    }

    fun forget(key: String) {
        live.remove(ref(key))
    }

    fun canReply(ref: String) = live.containsKey(ref)

    fun describe(ref: String): String? = live[ref]?.let { "${it.app} · ${it.title}" }

    fun app(ref: String): String? = live[ref]?.app

    /** Sends [text] into the notification's reply box. */
    fun send(context: Context, ref: String, text: String): String {
        val l = live[ref] ?: return "Couldn't send: that conversation's notification is gone (opened or dismissed). Ask the user to reply in the app."
        return try {
            val inputs = l.action.remoteInputs
            val intent = Intent()
            val results = Bundle()
            inputs.forEach { results.putCharSequence(it.resultKey, text) }
            RemoteInput.addResultsToIntent(inputs, intent, results)
            l.action.actionIntent.send(context, 0, intent)
            "Sent to ${l.title} on ${l.app}."
        } catch (e: Exception) {
            "Couldn't send: ${e.message}"
        }
    }
}
