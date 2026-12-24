package com.masterchief.v2.screen

import android.content.Context
import android.graphics.Rect
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.sound.Sfx
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

/**
 * Sending a message in another app, start to finish: make sure the message is in the box, ask the
 * user first only when it's sensitive, find the Send button (label, name, or its place beside the box),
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

    // ---------------- settings & history ----------------

    fun alwaysAsk(c: Context) = c.getSharedPreferences(PREFS, 0).getBoolean("always_ask", false)
    fun setAlwaysAsk(c: Context, on: Boolean) = c.getSharedPreferences(PREFS, 0).edit().putBoolean("always_ask", on).apply()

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

    // ---------------- sensitive messages ----------------

    private val money = Regex(
        "(₦|\\$|£|€|\\bngn\\b|\\busd\\b|\\bgbp\\b|\\beur\\b)\\s?\\d|\\d[\\d,.]*\\s?(k|m)?\\s?(naira|ngn|usd|dollars?|pounds?|euros?|bucks|btc|eth|sol|usdt|usdc)\\b|" +
            "\\b(bank|account number|acct|transfer|send me money|wire|payment|invoice|refund|loan|crypto|wallet address)\\b",
        RegexOption.IGNORE_CASE
    )
    private val longNumber = Regex("\\b\\d{8,}\\b|(\\d[ -]?){13,19}")
    private val secrets = Regex(
        "\\b(password|passcode|pin|otp|one[- ]time|verification code|security code|cvv|bvn|nin|ssn|social security|passport|" +
            "seed phrase|recovery phrase|private key|login details)\\b",
        RegexOption.IGNORE_CASE
    )

    /** Why this message should be checked by the user first, or null if it can just be sent. */
    fun sensitiveReason(c: Context, text: String, flagged: Boolean, why: String?, s: ScreenControl): String? = when {
        alwaysAsk(c) -> "you asked me to check every message with you"
        flagged -> why?.takeIf { it.isNotBlank() } ?: "it's a sensitive message"
        s.isSensitivePackage() -> "this is a money app"
        secrets.containsMatchIn(text) -> "it mentions passwords, codes or ID details"
        longNumber.containsMatchIn(text) -> "it contains an account or card number"
        money.containsMatchIn(text) -> "it's about money"
        else -> null
    }

    // ---------------- the flow ----------------

    const val NO_ACCESS =
        "NO ACCESS: Screen control is off. Tell the user to switch on Spartan OS in Systems → Permissions & startup → Phone Access → Screen control " +
            "(Android Accessibility settings)."
    const val STOPPED = "MISSION STOPPED BY THE USER. Do not continue; tell the user you stopped and what was done so far."

    /**
     * Sends the message in the app on screen. [text] is typed first if it isn't in the box yet;
     * [preferred] is an element the AI already identified as Send.
     */
    suspend fun send(
        context: Context,
        text: String?,
        element: Int? = null,
        preferred: Int? = null,
        flagged: Boolean = false,
        why: String? = null,
    ): String {
        val s = ScreenControl.instance ?: return NO_ACCESS
        if (Mission.stopped) return STOPPED
        s.describe()
        val app = s.currentAppLabel()

        // 1. The message must be in the box.
        val inBox = s.messageFieldText().orEmpty()
        val msg = (text?.trim()?.takeIf { it.isNotEmpty() } ?: inBox.ifBlank { Mission.lastTyped }).trim()
        if (msg.isBlank()) return "Nothing to send: the message box is empty. Type the message first (type_text), then call send_in_app."
        if (norm(inBox) != norm(msg)) {
            Mission.step("Typing “${msg.take(40)}”")
            val r = s.type(element, msg, false)
            if (!r.startsWith("Typed")) return r
            s.settle(1200)
            s.describe()
        }
        Mission.lastTyped = msg

        // 2. Sensitive messages go past the user first; everything else is sent straight away.
        sensitiveReason(context, msg, flagged, why, s)?.let { reason ->
            val ok = Mission.approve(context, "Send this? ($reason)", msg)
            if (Mission.stopped) return STOPPED
            if (!ok) {
                record(context, Record(System.currentTimeMillis(), app, msg, false, "You declined ($reason)"))
                return "USER DID NOT APPROVE sending this (flagged: $reason). It is still in the box, NOT sent. Ask what they'd like to change."
            }
            s.describe()
        }

        // 3. Find Send, tap it, and check it went.
        val snippet = msg.take(40)
        val before = s.countOnScreen(snippet)
        val tried = mutableListOf<Rect>()
        var tapped: String? = null
        for (round in 1..3) {
            if (Mission.stopped) return STOPPED
            if (round == 1) Mission.step("Locating the Send button")
            else { Mission.step("Checking the screen again for Send"); s.settle(1500); s.describe() }

            val pick = (if (round == 1 && preferred != null) s.target(preferred) else null)
                ?: s.sendCandidates().firstOrNull { c -> tried.none { it == c.bounds } }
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
            "type exactly “Spartan OS send test — you can ignore this.” and send it with send_in_app. Tap Send yourself — " +
            "don't ask me to. Then report which button you used and how you confirmed it was delivered."
}
