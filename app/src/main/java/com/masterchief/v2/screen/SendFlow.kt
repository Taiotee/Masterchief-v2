package com.masterchief.v2.screen

import android.content.Context
import android.graphics.Rect
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.messages.MessageGate
import com.masterchief.v2.messages.MessageRules
import com.masterchief.v2.sound.Sfx
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

/**
 * Sending a message in another app, start to finish: make sure the message is in the box, have the
 * user hear and approve it (always), find the Send button (label, name, or its place beside the box),
 * tap it, and prove it went: the box cleared or the message appeared in the conversation.
 * The user is asked to tap Send only when the button genuinely can't be found after looking again.
 */
object SendFlow {

    private const val PREFS = "send_flow"

    /** Words on a Send button, in the languages a phone is likely to use. */
    val sendWords = Regex(
        "(^|[^\\p{L}])(send|send message|send now|envoyer|enviar|senden|invia|inviare|verzenden|versturen|wyślij|gönder|kirim|отправить|gửi)([^\\p{L}]|$)|发送|發送|送信|전송|إرسال",
        RegexOption.IGNORE_CASE
    )
    val sendIds = Regex("\\b(send|submit|sendbutton|btnsend)\\b", RegexOption.IGNORE_CASE)

    /** Buttons that sit beside a message box but must never be mistaken for Send. */
    val notSend = Regex(
        "\\b(mic|microphone|voice|record|recording|audio|attach|attachment|clip|camera|photo|picture|image|gallery|emoji|emoticon|" +
            "sticker|gif|plus|add|more|menu|options|back|navigate up|call|video|search|close|cancel|clear|delete|keyboard|money|" +
            "payment|pay|cash|gift|location|contact|file|document|feedback|invite|report|schedule|stop|regenerate|copy|share|like)\\b",
        RegexOption.IGNORE_CASE
    )

    fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    // ---------------- history ----------------

    data class Record(val time: Long, val app: String, val text: String, val ok: Boolean, val detail: String)

    fun history(c: Context): List<Record> = runCatching {
        val a = JSONArray(c.getSharedPreferences(PREFS, 0).getString("history", "[]"))
        (0 until a.length()).map { i ->
            a.getJSONObject(i).let { Record(it.getLong("t"), it.getString("app"), it.getString("text"), it.getBoolean("ok"), it.getString("d")) }
        }
    }.getOrDefault(emptyList())

    private fun record(c: Context, r: Record) {
        val list = (listOf(r) + history(c)).take(8)
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("t", it.time).put("app", it.app).put("text", it.text.take(120)).put("ok", it.ok).put("d", it.detail)) }
        c.getSharedPreferences(PREFS, 0).edit().putString("history", a.toString()).apply()
    }

    // ---------------- the flow ----------------

    const val NO_ACCESS =
        "NO ACCESS: Screen control is off. Tell the user to switch on Spartan OS in Systems → Permissions & startup → Phone Access → Screen control " +
            "(Android Accessibility settings)."
    const val STOPPED = "MISSION STOPPED BY THE USER. Do not continue; tell the user you stopped and what was done so far."

    /**
     * Gets a message ready in the app on screen: types it into the box if it isn't there, then holds it for the user's
     * approval ([MessageGate]). It is only sent by [deliver], once the user has heard it and agreed.
     * [to] is who it's for; [then] what's left to do afterwards.
     */
    suspend fun prepare(
        context: Context,
        text: String?,
        element: Int? = null,
        flagged: Boolean = false,
        why: String? = null,
        to: String? = null,
        then: String? = null,
    ): String {
        val s = ScreenControl.instance ?: return NO_ACCESS
        if (Mission.stopped) return STOPPED
        s.describe()
        val app = s.currentAppLabel()
        val pkg = s.currentPackage()

        val inBox = s.messageFieldText().orEmpty()
        var msg = (text?.trim()?.takeIf { it.isNotEmpty() } ?: inBox.ifBlank { Mission.lastTyped }).trim()
        if (msg.isBlank()) return "Nothing to send: the message box is empty. Type the message first (type_text), then call send_in_app."
        if (!MessageRules.same(inBox, msg)) {
            Mission.step("Typing “${msg.take(40)}”")
            val r = s.type(element, msg, false)
            if (!r.startsWith("Typed")) return r
            s.settle(1200)
            s.describe()
            // some apps change what's typed: what is really in the box is what the user must hear
            s.messageFieldText()?.takeIf { it.isNotBlank() && !MessageRules.same(it, msg) }?.let { msg = it }
        }
        Mission.lastTyped = msg
        val final = msg

        // the name on the screen is who will really get it, whatever the AI meant
        val title = s.chatTitle()
        val who = (title ?: to?.trim()?.takeIf { it.isNotEmpty() } ?: "the open chat") + " on $app"
        val reason = MessageRules.sensitive(msg) ?: if (s.isSensitivePackage()) "this is a money app" else if (flagged) (why?.takeIf { it.isNotBlank() } ?: "it's a sensitive message") else null
        Mission.held = true
        return MessageGate.hold(
            context, app.uppercase(), "Message → $who", "Message", who, final, key = "app:$pkg:${title.orEmpty()}", why = reason, inApp = app, then = then,
        ) { deliver(context, pkg, app, title, final) }
    }

    /** The user approved it: goes back to that same chat if they've left it, checks it is the same one, and sends. */
    private suspend fun deliver(context: Context, pkg: String, app: String, title: String?, msg: String): String {
        val s = ScreenControl.instance ?: return "Couldn't send: screen control is off."
        val control = com.masterchief.v2.ai.JobControl()
        Mission.begin(control)
        val out = try {
            if (s.currentPackage() != pkg) {
                Mission.step("Going back to $app")
                runCatching { context.startActivity(context.packageManager.getLaunchIntentForPackage(pkg)!!.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                for (i in 0 until 20) { if (s.currentPackage() == pkg) break; delay(300) }
                s.settle(2000)
            }
            s.describe()
            val here = s.messageFieldText()
            when {
                Mission.stopped -> "Not sent: you stopped it."
                s.currentPackage() != pkg -> "Couldn't get back to $app, so I haven't sent it."
                title != null && !s.titleShown(title) -> "Not sent: $app isn't showing the chat with $title any more. Open it and ask me again."
                here == null -> "Not sent: I can't find the message box in $app any more. Open the chat and ask me again."
                !MessageRules.same(here, msg) && !(here.isBlank() && title != null && refill(s, msg)) -> "Not sent: the message in the box has changed. Ask me again and I'll read you the new one."
                else -> {
                    val r = tapSend(context, s, app, msg)
                    val to = title?.let { " to $it" }.orEmpty()
                    when {
                        r.startsWith("SENT") -> "Sent your message$to on $app."
                        r.startsWith("COULD NOT FIND") -> "Couldn't find the Send button in $app. The message is typed in the box: please tap Send yourself."
                        r == STOPPED -> "Not sent: you stopped it."
                        else -> "Couldn't confirm it went$to on $app. Please check the chat before trying again."
                    }
                }
            }
        } finally {
            Mission.finished(control)
        }
        Mission.end(if (out.startsWith("Sent")) out else "⚠ $out")
        return out
    }

    /** The box was emptied while the user was deciding: puts the approved words back, and only those. */
    private suspend fun refill(s: ScreenControl, msg: String): Boolean {
        if (!s.fillMessageBox(msg)) return false
        s.settle(800)
        s.describe()
        return MessageRules.same(s.messageFieldText().orEmpty(), msg)
    }

    private suspend fun tapSend(context: Context, s: ScreenControl, app: String, msg: String): String {
        // 3. Find Send, tap it, and check it went.
        val snippet = msg.take(40)
        val before = s.countOnScreen(snippet)
        val tried = mutableListOf<Rect>()
        var tapped: String? = null
        for (round in 1..3) {
            if (Mission.stopped) return STOPPED
            if (round == 1) Mission.step("Locating the Send button")
            else { Mission.step("Checking the screen again for Send"); s.settle(1500); s.describe() }

            val pick = s.sendCandidates().firstOrNull { c -> tried.none { it == c.bounds } }
            if (pick != null) {
                tried += pick.bounds
                tapped = pick.label
                Mission.step("Tapping Send")
                if (!s.tapTarget(pick)) continue
                s.settle(2500)
                verify(s, snippet, before)?.let { proof -> return success(context, app, msg, "found it by ${pick.why}", proof) }
                // Not sent. If that tap opened a menu or sheet over the box, close it before trying again.
                if (s.messageField() == null) { s.press("back"); s.settle() }
                continue
            }
            if (round >= 2) {
                // Nothing recognisable in the screen's labels: look at the picture for the send icon.
                Mission.step("Looking for the Send icon")
                val spot = visionFind(s) ?: continue
                val (px, py) = s.displayPoint(spot.first, spot.second)
                if (tried.any { it.contains(px, py) }) continue
                tried += Rect(px - 40, py - 40, px + 40, py + 40)
                tapped = "the send icon"
                s.tapDisplayFraction(spot.first, spot.second)
                s.settle(2500)
                verify(s, snippet, before)?.let { proof -> return success(context, app, msg, "found it by looking at the screen (send icon)", proof) }
                if (s.messageField() == null) { s.press("back"); s.settle() }
            }
        }
        // Last resort: the keyboard's Send key, only where Enter can't just add a new line.
        if (s.pressEnterIfSingleLine()) {
            s.settle(2000)
            verify(s, snippet, before)?.let { proof -> return success(context, app, msg, "used the keyboard's Send key", proof) }
        }

        SpartanApp.instance.sounds.play(Sfx.ERROR, 0.5f)
        return if (tapped == null) {
            record(context, Record(System.currentTimeMillis(), app, msg, false, "Couldn't identify a Send button (checked twice and looked at the screen)"))
            "COULD NOT FIND THE SEND BUTTON in $app after checking the screen twice and looking at a screenshot. The message is typed in the box. " +
                "Now — and only now — ask the user to tap Send, and tell them where the message box is."
        } else {
            record(context, Record(System.currentTimeMillis(), app, msg, false, "Tapped “${tapped.take(30)}” but couldn't confirm it sent"))
            "NOT CONFIRMED: tapped “$tapped” in $app but the box didn't clear and the message didn't appear. Call read_screen: if the " +
                "message shows as sent, say so; otherwise ask the user to check and tap Send. Do NOT type it again (avoid a double send)."
        }
    }

    /** Proof the message went: the box cleared and/or the message now shows in the conversation. */
    private suspend fun verify(s: ScreenControl, snippet: String, before: Int): String? {
        val key = norm(snippet).take(20)
        for (i in 0 until 9) {
            val box = s.messageFieldText()
            val cleared = box != null && (box.isBlank() || !norm(box).contains(key))
            val appeared = s.countOnScreen(snippet) > before
            if (cleared && appeared) return "the text box cleared and the message now shows in the conversation"
            if (appeared && i >= 2) return "the message now shows in the conversation"
            if (cleared && i >= 3) return "the text box cleared (the message left the box)"
            delay(400)
        }
        return null
    }

    private fun success(c: Context, app: String, msg: String, how: String, proof: String): String {
        record(c, Record(System.currentTimeMillis(), app, msg, true, "${how.replaceFirstChar { it.uppercase() }} — $proof"))
        Mission.did("sent “${msg.take(40)}” in $app")
        SpartanApp.instance.sounds.play(Sfx.SENT)
        runCatching { com.masterchief.v2.extras.Medals.add(c, "courier") }
        return "SENT in $app ✓ — I $how and tapped it myself; verified: $proof. Tell the user it's sent."
    }

    /** Asks the vision model where the send button is, as fractions of the screenshot. */
    private suspend fun visionFind(s: ScreenControl): Pair<Float, Float>? {
        val jpeg = s.screenshot() ?: return null
        val q = "This is a phone screenshot. A message has been typed into a text box. Find the button that SENDS it " +
            "(usually a paper-plane or arrow icon right next to the box — NOT the microphone, emoji, attach, camera or plus buttons). " +
            "Reply with ONLY JSON: {\"x\": <0-1 fraction of image width>, \"y\": <0-1 fraction of image height>} for the centre " +
            "of that button, or {\"none\": true} if there is no send button."
        val r = runCatching { SpartanApp.instance.router.vision(q, jpeg) }.getOrNull() ?: return null
        val x = Regex("\"x\"\\s*:\\s*([0-9.]+)").find(r)?.groupValues?.get(1)?.toFloatOrNull() ?: return null
        val y = Regex("\"y\"\\s*:\\s*([0-9.]+)").find(r)?.groupValues?.get(1)?.toFloatOrNull() ?: return null
        return if (x in 0.01f..0.99f && y in 0.01f..0.99f) x to y else null
    }

    /** The prompt behind "Test sending in Muse": the whole flow, end to end, by Master Chief. */
    fun testPrompt(appName: String = "Muse") =
        "SEND TEST: open the $appName app, get to a chat where you can type a message (start a new chat if needed), " +
            "type exactly “Spartan OS send test — you can ignore this.” and send it with send_in_app."
}
