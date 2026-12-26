package com.masterchief.v2.screen

import android.content.Context
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.ai.ToolSpec
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** The tools that let the AI see the screen and operate apps. */
object ScreenTools {

    private fun schema(vararg props: Triple<String, String, String>) = buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject {
            props.forEach { (n, t, d) -> put(n, buildJsonObject { put("type", t); put("description", d) }) }
        })
    }

    val specs = listOf(
        ToolSpec(
            "read_screen",
            "Read what's on the phone screen right now: the app in front and a numbered list of its elements " +
                "(buttons, fields, list items, text). Use the numbers with tap / type_text.",
            schema(), "screen"
        ),
        ToolSpec(
            "look_at_screen",
            "Take a screenshot and look at it (for pictures, charts, layouts, or when read_screen shows too little).",
            schema(Triple("question", "string", "What to find out from the screen")), "screen"
        ),
        ToolSpec(
            "tap",
            "Tap an element on screen by its number from read_screen (preferred) or by its visible text. Returns the new screen.",
            schema(
                Triple("element", "integer", "Element number from the latest screen"),
                Triple("text", "string", "Or: the visible text/label to tap"),
                Triple("long_press", "boolean", "Long-press instead of tap"),
            ), "screen"
        ),
        ToolSpec(
            "type_text",
            "Type text into a field (by number, or the focused field). submit=true runs a search, or — in a message box — hands the " +
                "message over for the user's approval exactly like send_in_app. Returns the new screen.",
            schema(
                Triple("text", "string", "What to type (replaces the field's content)"),
                Triple("element", "integer", "Field number from the latest screen (optional)"),
                Triple("submit", "boolean", "Press Enter after typing"),
            ), "screen"
        ),
        ToolSpec(
            "send_in_app",
            "SEND a message in the app on screen (chat, DM, comment box…). Types `text` into the box if it isn't there yet and holds it: Spartan " +
                "reads it to the user word for word, takes their spoken approval, then finds and taps Send itself and checks it arrived. " +
                "End your turn right after calling it. Read the latest messages in the chat first and write with them in mind.",
            schema(
                Triple("text", "string", "The message (optional if already typed in the box)"),
                Triple("to", "string", "Who it's for: the person or group"),
                Triple("then", "string", "What is still left of the user's request after this message is sent (it's carried on by itself), or leave out"),
                Triple("element", "integer", "The message box number from read_screen (optional)"),
                Triple("sensitive", "boolean", "true for ID/health/legal details, emotionally charged or important messages, or messages to a boss, a group or someone new"),
                Triple("sensitive_reason", "string", "Why it's sensitive, in a few words"),
            ), "screen"
        ),
        ToolSpec(
            "scroll",
            "Scroll the screen: down, up, left or right. Returns the new screen.",
            schema(Triple("direction", "string", "down, up, left or right")), "screen"
        ),
        ToolSpec(
            "press",
            "Press a system button: back, home, recents, notifications or quick_settings. Returns the new screen.",
            schema(Triple("button", "string", "back, home, recents, notifications, quick_settings")), "screen"
        ),
        ToolSpec(
            "wait",
            "Wait a few seconds for something to load, then return the new screen.",
            schema(Triple("seconds", "integer", "1–10")), "screen"
        ),
    )

    private val names = specs.map { it.name }.toSet()
    fun handles(name: String) = name in names

    private const val NO_ACCESS = SendFlow.NO_ACCESS
    private const val STOPPED = SendFlow.STOPPED

    /** Apps where confirming only saves the user's own entry (alarms, events, reminders, tasks, notes). */
    private val calmApps = Regex("clock|alarm|calendar|remind|tasks|todo|keep|notes|memo", RegexOption.IGNORE_CASE)
    private val stillRisky = Regex(
        "\\b(send|post|publish|share|pay|payment|purchase|buy|order|checkout|transfer|delete|remove|erase|upload|donate)\\b",
        RegexOption.IGNORE_CASE
    )

    /** Words on a button that mean the step acts for the user, so it needs their approval first. */
    private val risky = Regex(
        "\\b(send|post|publish|share|tweet|reply all|pay|payment|purchase|buy|order|checkout|check out|book|reserve|" +
            "confirm|transfer|withdraw|delete|remove|erase|submit|subscribe|upload|donate|sign up|place order|proceed to pay|top ?up)\\b",
        RegexOption.IGNORE_CASE
    )

    /** A box to look something up in, not to write to someone. */
    private fun searchBox(field: String) = Regex("search|find|url|address|where|to\\b|from\\b", RegexOption.IGNORE_CASE).containsMatchIn(field) &&
        !Regex("message|reply|comment|chat|write|say something|caption|post", RegexOption.IGNORE_CASE).containsMatchIn(field)

    private fun int(a: JsonObject, k: String) = (a[k] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }
    private fun str(a: JsonObject, k: String) = (a[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    private fun bool(a: JsonObject, k: String) = (a[k] as? JsonPrimitive)?.let { it.booleanOrNull ?: (it.contentOrNull == "true") } ?: false

    private suspend fun after(s: ScreenControl, result: String): String {
        s.settle()
        return "$result\n\n${s.describe()}"
    }

    private const val OWN = "NOT DONE: this is on Spartan OS's own screen, and only the user may press or type it (approvals, security, keys, permissions and " +
        "deleting are theirs). open_page takes them to any of Spartan's pages and change_setting changes everyday settings. If neither does it, open the page and tell the user what to press there."

    suspend fun run(context: Context, name: String, args: JsonObject): String {
        val s = ScreenControl.instance ?: return NO_ACCESS
        if (Mission.stopped) return STOPPED
        // Approvals live on Spartan's own screens and in its chat: those are the user's to press and type, never the AI's.
        val ownScreen = s.currentPackage() == context.packageName
        if (ownScreen && name in setOf("type_text", "send_in_app")) return OWN
        // a message from this request is waiting for the user's yes: the screen stays as it is
        if (Mission.held) return com.masterchief.v2.messages.MessageGate.HELD
        return when (name) {
            "read_screen" -> { Mission.step("Reading the screen"); s.describe() }

            "look_at_screen" -> {
                Mission.step("Looking at the screen")
                val q = str(args, "question") ?: "Describe what is on this phone screen in detail."
                val jpeg = s.screenshot() ?: return "Couldn't take a screenshot — this app blocks it (common in banking apps). Use read_screen instead."
                runCatching { SpartanApp.instance.router.vision("This is a screenshot of the user's phone. $q", jpeg) }
                    .getOrElse { it.message ?: "Couldn't look at the screen." }
            }

            "tap" -> {
                if (str(args, "text") != null || int(args, "element") != null) s.describe() // fresh element list
                val n = int(args, "element") ?: str(args, "text")?.let { s.findByText(it) }
                    ?: return "No element matches. Call read_screen and use an element number."
                val label = s.labelOf(n) ?: return "Element $n isn't on the screen any more. Call read_screen."
                if (ownScreen || s.currentPackage() == context.packageName) {
                    if (!com.masterchief.v2.local.Pages.mayPress(com.masterchief.v2.MainActivity.tabNow, com.masterchief.v2.ui.screens.SettingsJump.showing, label)) return OWN
                    Mission.step("Tapping “${label.take(40)}”")
                    return after(s, if (s.tap(n, false)) "Tapped “$label”." else "Tap failed.")
                }
                // Send in a chat with a message waiting in the box (labelled or just an icon): the user hears it first, like send_in_app.
                if (!s.isSensitivePackage() && !s.messageFieldText().isNullOrBlank() &&
                    (SendFlow.sendWords.containsMatchIn(label) || (!searchBox(s.messageFieldLabel()) && s.isSendButton(n)))
                ) return SendFlow.prepare(context, null)
                // In clock, calendar, reminder, to-do and notes apps, "Confirm" / "Save" / "Book" just saves your own entry:
                // only deleting, sending, sharing or paying there still needs approval.
                val calmApp = calmApps.containsMatchIn(s.currentPackage())
                val needsOk = (if (calmApp) stillRisky.containsMatchIn(label) else risky.containsMatchIn(label)) || s.isSensitivePackage()
                if (needsOk) {
                    val ok = Mission.approve(context, "Tap “${label.take(60)}”", Mission.lastTyped)
                    if (Mission.stopped) return STOPPED
                    if (!ok) return "USER DID NOT APPROVE tapping “$label”. Do not tap it; ask the user what to do instead."
                    s.describe() // the screen may have shifted while approving
                    val again = s.findByText(label) ?: n
                    Mission.step("Tapping “${label.take(40)}”")
                    after(s, if (s.tap(again, bool(args, "long_press"))) "Tapped “$label” (approved)." else "Tap failed.")
                } else {
                    Mission.step("Tapping “${label.take(40)}”")
                    after(s, if (s.tap(n, bool(args, "long_press"))) "Tapped “$label”." else "Tap failed — try another element or look_at_screen.")
                }
            }

            "type_text" -> {
                val text = str(args, "text") ?: return "Nothing to type."
                val n = int(args, "element")
                val submit = bool(args, "submit")
                if (n != null) s.describe()
                val field = s.fieldLabel(n)
                Mission.lastTyped = text
                if (submit && !searchBox(field)) {
                    // A chat, comment or post box: the user hears it and approves it, then it's sent and checked.
                    return SendFlow.prepare(context, text, n, flagged = bool(args, "sensitive"), why = str(args, "sensitive_reason"))
                }
                Mission.step("Typing “${text.take(40)}”")
                after(s, s.type(n, text, submit))
            }

            "send_in_app" -> SendFlow.prepare(
                context, str(args, "text"), int(args, "element"),
                bool(args, "sensitive"), str(args, "sensitive_reason"), str(args, "to"), str(args, "then"),
            )

            "scroll" -> {
                val dir = str(args, "direction") ?: "down"
                Mission.step("Scrolling $dir")
                after(s, if (s.scroll(dir)) "Scrolled $dir." else "Couldn't scroll.")
            }

            "press" -> {
                val b = str(args, "button") ?: "back"
                Mission.step("Pressing $b")
                after(s, if (s.press(b)) "Pressed $b." else "Couldn't press $b.")
            }

            "wait" -> {
                val sec = (int(args, "seconds") ?: 2).coerceIn(1, 10)
                Mission.step("Waiting ${sec}s for the app")
                delay(sec * 1000L)
                after(s, "Waited ${sec}s.")
            }

            else -> "Unknown screen tool $name"
        }
    }
}
