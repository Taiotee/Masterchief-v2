package com.masterchief.v2.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.util.Base64
import androidx.core.content.ContextCompat
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.ai.Http
import com.masterchief.v2.ai.Personas
import com.masterchief.v2.conversation.Persona
import com.masterchief.v2.data.VoiceSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

/**
 * Live conversation, the way people talk: one continuous two-way audio stream with Gemini Live (the user's
 * Gemini key). Gemini hears the user the whole time — while Cortana or Chief is speaking too — decides when
 * they've finished, stops at once when they cut in, and answers in its own natural voice with almost no delay.
 * Cortana's and Chief's characters, memory, recent chat and every phone tool come along; each exchange is
 * written into the chat as usual.
 */
object LiveTalk {

    private const val IN_RATE = 16000
    private const val CHUNK = 800                     // 50 ms of microphone audio per message
    private const val WS = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    private const val MODELS = "https://generativelanguage.googleapis.com/v1beta/models?pageSize=1000"
    private const val FALLBACK_MODEL = "gemini-3.1-flash-live-preview"
    private const val PREFS = "live_talk"

    enum class Phase { LISTENING, THINKING, SPEAKING }

    /** The tools a live call keeps if the full set is refused: operating the screen and the everyday actions. */
    internal val CORE_TOOLS = setOf(
        "read_screen", "look_at_screen", "tap", "type_text", "send_in_app", "scroll", "press", "wait",
        "open_app", "list_apps", "get_notifications", "get_text_messages", "search_contacts", "get_calendar",
        "set_reminder", "set_alarm", "list_reminders", "web_search", "read_webpage", "remember", "recall",
        "do_not_disturb", "set_brightness", "quiet_mode", "get_weather", "device_status", "reply_to_notification",
        "get_emails", "read_email", "run_routine", "needs_attention", "set_listening",
    )

    private const val TOOL_RULES = "\n\nDOING THINGS ON THE PHONE: you act ONLY by calling tools — saying you did something does " +
        "nothing. For any action (open, tap, type, send, scroll, set, switch, play, call…) call the tool FIRST, wait for its " +
        "result, then say what the result says. Never say \"done\", \"opened\", \"sent\" or similar before a tool result " +
        "confirms it. To operate an app: open_app, then read_screen, then tap / type_text / scroll, checking the screen after " +
        "each step. If a tool says screen control is off, or it failed, tell the user plainly — never pretend."

    private const val NO_TOOLS_RULES = "\n\nIMPORTANT — IN THIS LIVE CALL YOU HAVE NO PHONE TOOLS: you cannot open apps, tap, " +
        "type, send, set alarms or change anything on the phone. Never say or suggest that you did. If the user asks for an " +
        "action, say briefly: \"I can't operate the phone in this live call — ask me in the chat, or say it again in a moment " +
        "and I'll reconnect with phone control.\""

    /** First-person claims of having acted on the phone ("I've opened…", "Done.") — checked against real tool calls. */
    internal val CLAIM = Regex(
        "\\b(i'?ve|i have|i just|i|i'll now have)\\s+(opened|tapped|sent|typed|scrolled|set|turned|called|launched|started|switched|" +
            "closed|played|messaged|texted|replied|deleted|cleared|enabled|disabled|muted|dimmed|silenced|scheduled|booked|searched|added|created)\\b" +
            "|^\\s*(done|all done|opening|opened|sent|tapping)\\b",
        RegexOption.IGNORE_CASE
    )

    /** A tool call written out as text by the model, e.g. call:open_app{app_name:"Settings"}. */
    internal val SPOKEN_CALL = Regex("""(?:call|tool_code|print)\s*:?\s*\(?\s*([a-z_][a-z0-9_]*)\s*[{(]([^{}()]*)[})]\)?""")

    /** The caption without any tool call written out as text. */
    private fun shown(b: CharSequence) = SPOKEN_CALL.replace(b, "").replace(PARTIAL_CALL, "").trim()
    private val PARTIAL_CALL = Regex("""(?:call|tool_code)\s*:\s*[a-z_]*\s*\{[^}]*$""")

    /** Arguments from a written-out call; names the tool doesn't have are matched to its parameters. */
    internal fun spokenArgs(text: String, spec: com.masterchief.v2.ai.ToolSpec): JsonObject {
        val props = (spec.parameters["properties"] as? JsonObject)?.keys.orEmpty().toList()
        val required = (spec.parameters["required"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
        val pairs = Regex("""([A-Za-z_][A-Za-z0-9_]*)\s*[:=]\s*(?:"([^"]*)"|'([^']*)'|([^,]+))""").findAll(text).map { m ->
            m.groupValues[1] to (m.groupValues[2].ifEmpty { m.groupValues[3] }.ifEmpty { m.groupValues[4].trim() })
        }.toList()
        val used = mutableSetOf<String>()
        return buildJsonObject {
            pairs.forEach { (k, v) ->
                val key = when {
                    k in props -> k
                    else -> props.firstOrNull { p -> p !in used && (k.contains(p) || p.contains(k)) }
                        ?: required.firstOrNull { it !in used } ?: props.firstOrNull { it !in used } ?: k
                }
                used += key
                val n = v.toLongOrNull()
                when {
                    v == "true" || v == "false" -> put(key, v == "true")
                    n != null -> put(key, n)
                    else -> put(key, v)
                }
            }
        }
    }

    /** What the screen shows while a live conversation runs (always called on the caller's thread). */
    interface Ui {
        fun phase(p: Phase) {}
        fun user(text: String) {}
        fun reply(text: String) {}
        fun status(text: String) {}
    }

    @Volatile private var hushed = false
    @Volatile private var endRequested = false
    @Volatile private var player: Player? = null

    /** Tap while she talks: stop her voice now (she keeps listening). */
    fun hush() { hushed = true; player?.flush() }

    /** End the live conversation. */
    fun end() { endRequested = true; player?.flush() }

    /** Why live mode last failed to start, for the Voice panel. */
    @Volatile var lastError: String = ""
        private set

    /** Why the chosen live engine can't start right now, in plain words. */
    suspend fun whyNot(context: Context): String =
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            "Spartan doesn't have microphone permission"
        else if (!com.masterchief.v2.ai.ApiSwitch.on(com.masterchief.v2.ai.ApiSwitch.Api.GEMINI))
            "Google Gemini is switched off (Systems → Connections)"
        else if (runCatching { SpartanApp.instance.settings.current().geminiKey.isBlank() }.getOrDefault(true))
            "no Gemini key is set (Systems → AI)"
        else "it's paused after a failure; try again in a minute"

    suspend fun usable(context: Context, settings: VoiceSettings): Boolean {
        if (!settings.liveVoice) return false
        if (!com.masterchief.v2.ai.ApiSwitch.on(com.masterchief.v2.ai.ApiSwitch.Api.GEMINI)) return false
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false
        if (settings.liveFallback && System.currentTimeMillis() < context.getSharedPreferences(PREFS, 0).getLong("cool", 0)) return false
        return runCatching { SpartanApp.instance.settings.current().geminiKey.isNotBlank() }.getOrDefault(false)
    }

    /** Live models that can't hold a conversation (translation, music, images…). */
    private val NOT_FOR_TALK = Regex("translat|music|image|video|tts|embed|transcri|robot|computer|lyria|veo|imagen", RegexOption.IGNORE_CASE)

    /** The live models this key can use for a conversation, best first (cached for a day). */
    /** The live conversation models this key can use, for the Voice panel's choice. */
    suspend fun models(c: Context): List<String> {
        val key = SpartanApp.instance.settings.current().geminiKey
        if (key.isBlank()) return emptyList()
        return candidates(c, key)
    }

    private suspend fun candidates(c: Context, key: String): List<String> {
        val p = c.getSharedPreferences(PREFS, 0)
        val bad = if (System.currentTimeMillis() - p.getLong("bad_t", 0) < 86_400_000L) p.getStringSet("bad", emptySet()).orEmpty() else emptySet()
        val cached = p.getString("list", null)?.takeIf { System.currentTimeMillis() - p.getLong("list_t", 0) < 86_400_000L }
        val names = cached?.split(',')?.filter { it.isNotBlank() } ?: runCatching {
            Http.get(MODELS, mapOf("x-goog-api-key" to key)).jsonObject["models"]!!.jsonArray.mapNotNull { m ->
                val o = m.jsonObject
                val name = (o["name"] as? JsonPrimitive)?.contentOrNull?.removePrefix("models/") ?: return@mapNotNull null
                val methods = o["supportedGenerationMethods"]?.jsonArray?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
                name.takeIf { "bidiGenerateContent" in methods && name.startsWith("gemini") && !NOT_FOR_TALK.containsMatchIn(name) }
            }
        }.getOrNull()?.also { p.edit().putString("list", it.joinToString(",")).putLong("list_t", System.currentTimeMillis()).apply() }
        fun ver(n: String) = Regex("gemini-(\\d+(?:\\.\\d+)?)").find(n)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
        val ranked = names.orEmpty().sortedWith(
            compareByDescending<String> { it.contains("live") || it.contains("native-audio") || it.contains("dialog") }
                .thenByDescending { ver(it) }
                .thenByDescending { it.contains("flash") }
                .thenBy { it.contains("exp") }
                .thenByDescending { it }
        )
        val good = ranked.filter { it !in bad }.ifEmpty { ranked }
        return (listOfNotNull(p.getString("model", null)?.takeIf { it in good }) + good + FALLBACK_MODEL).distinct()
    }

    private suspend fun model(c: Context, key: String): String = candidates(c, key).first()

    /** This model can't talk at all (e.g. a translation-only model): don't pick it again today. */
    private fun markBad(c: Context, model: String) {
        val p = c.getSharedPreferences(PREFS, 0)
        p.edit().putStringSet("bad", p.getStringSet("bad", emptySet()).orEmpty() + model).putLong("bad_t", System.currentTimeMillis()).apply()
        if (p.getString("model", null) == model) p.edit().remove("model").apply()
    }

    /** This model didn't react once; a second time in a day and it's set aside (one hiccup is forgiven). */
    private fun strike(c: Context, model: String) {
        val p = c.getSharedPreferences(PREFS, 0)
        val k = "strike_$model"
        val recent = System.currentTimeMillis() - p.getLong(k, 0) < 86_400_000L
        if (recent) markBad(c, model) else p.edit().putLong(k, System.currentTimeMillis()).apply()
    }

    private fun markGood(c: Context, model: String) {
        c.getSharedPreferences(PREFS, 0).edit().putString("model", model).remove("strike_$model").apply()
    }

    // ---------------------------------------------------------------- phone control check

    /** The last check of phone control in live calls: (ok, when, Google's reason if refused). */
    fun phoneControlStatus(c: Context): Triple<Boolean?, Long, String> {
        val p = c.getSharedPreferences(PREFS, 0)
        val at = p.getLong("tools_checked_at", 0)
        if (at == 0L) return Triple(null, 0, "")
        val err = p.getString("tools_error", "").orEmpty()
        return Triple(err.isBlank(), at, err)
    }

    /**
     * Asks Google whether a live call with ALL the phone tools is accepted (setup only: nothing is said, nothing is
     * charged). Runs after every update and once a day; if it's refused, you get a notification with Google's reason,
     * so phone control can never be dropped silently again. Returns the problem, or null when all is well.
     */
    suspend fun checkPhoneControl(context: Context, force: Boolean = false): String? {
        val app = SpartanApp.instance
        val s = app.settings.current()
        if (!force && !s.voice.liveVoice) return null
        val key = s.geminiKey
        if (key.isBlank() || !com.masterchief.v2.ai.ApiSwitch.on(com.masterchief.v2.ai.ApiSwitch.Api.GEMINI)) return null
        val p = context.getSharedPreferences(PREFS, 0)
        val ver = com.masterchief.v2.BuildConfig.VERSION_CODE
        val now = System.currentTimeMillis()
        if (!force && p.getInt("tools_ver", 0) == ver && now - p.getLong("tools_checked_at", 0) < 20 * 3_600_000L) return null
        val kit = app.conversation.toolKit() ?: return null
        val model = s.voice.liveModel.ifBlank { candidates(context, key).firstOrNull() ?: FALLBACK_MODEL }
        val conn = connect(key, setupJson(model, "Setup check.", null, kit.first, lite = false))
        val ok = withTimeoutOrNull(12_000) { conn.ready.await() } == true
        runCatching { conn.ws.close(1000, "check") }
        if (ok) {
            p.edit().putInt("tools_ver", ver).putLong("tools_checked_at", now).remove("tools_error")
                .remove("full_failed_at").apply()
            note("Phone control check: Google accepted all ${kit.first.size} phone tools ✓")
            return null
        }
        val why = conn.closeReason.ifBlank { "no answer within 12 s" }
        if (isNetwork(why) || why.startsWith("no answer")) return null   // couldn't reach Google: not a verdict
        p.edit().putInt("tools_ver", ver).putLong("tools_checked_at", now).putString("tools_error", why.take(400)).apply()
        note("Phone control check: Google REFUSED the phone tools: $why")
        com.masterchief.v2.auto.Presence.notify(
            context, "Live calls can't control the phone",
            "Google refused Spartan's phone tools for live calls ($model): ${why.take(200)}. Live calls will use the core tools " +
                "or tell you they can't act. Send this message to whoever maintains Spartan so it can be fixed.",
            android.content.Intent(context, com.masterchief.v2.MainActivity::class.java)
        )
        return why
    }

    private fun isNetwork(e: String) = Regex("resolve host|UnknownHost|No address|unreachable|timed? ?out|failed to connect|Connection reset|Software caused|ECONN|ENET", RegexOption.IGNORE_CASE).containsMatchIn(e)

    private fun failed(c: Context, why: String) {
        lastError = why
        c.getSharedPreferences(PREFS, 0).edit().putLong("cool", System.currentTimeMillis() + 2 * 60_000L).apply()
    }

    // ---------------------------------------------------------------- what happened (shown in Voice)

    private val logLines = ArrayDeque<String>()
    private val _log = kotlinx.coroutines.flow.MutableStateFlow("")
    /** The last live session, step by step, so a failure can be seen and reported. */
    val log: kotlinx.coroutines.flow.StateFlow<String> = _log

    private fun note(s: String) {
        val line = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date()) + "  " + s
        synchronized(logLines) {
            logLines.addLast(line)
            while (logLines.size > 40) logLines.removeFirst()
            _log.value = logLines.joinToString("\n")
        }
    }

    /** Clears a failure pause so live conversation is tried again straight away. */
    fun retryNow(c: Context) { c.getSharedPreferences(PREFS, 0).edit().remove("cool").remove("list").apply(); lastError = "" }

    // ---------------------------------------------------------------- the connection

    private class Conn(val ws: WebSocket, val incoming: Channel<JsonObject>, val ready: CompletableDeferred<Boolean>) {
        @Volatile var closeReason = ""
    }

    private fun connect(key: String, setup: JsonObject): Conn {
        val incoming = Channel<JsonObject>(Channel.UNLIMITED)
        val ready = CompletableDeferred<Boolean>()
        lateinit var conn: Conn
        val client = Http.client.newBuilder().readTimeout(0, TimeUnit.SECONDS).pingInterval(15, TimeUnit.SECONDS).build()
        val ws = client.newWebSocket(
            Request.Builder().url(WS).header("x-goog-api-key", key).build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { note("Connected to Gemini; sending setup…") }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val o = runCatching { Http.json.parseToJsonElement(text).jsonObject }.getOrNull()
                    if (o == null) { note("Unreadable message: ${text.take(120)}"); return }
                    if (o.containsKey("setupComplete")) { note("Setup accepted ✓"); ready.complete(true) }
                    else {
                        (o["error"] as? JsonObject)?.let { note("Gemini error: ${it.toString().take(300)}") }
                        incoming.trySend(o)
                    }
                }
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) = onMessage(webSocket, bytes.utf8())
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    conn.closeReason = "$code ${reason.take(300)}".trim()
                    note("Gemini closed the connection: ${conn.closeReason}")
                    ready.complete(false); incoming.close()
                    webSocket.close(1000, null)
                }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { ready.complete(false); incoming.close() }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val body = runCatching { response?.body?.string()?.take(300) }.getOrNull().orEmpty()
                    conn.closeReason = response?.let { "HTTP ${it.code} ${it.message} $body".trim() } ?: (t.message ?: "connection failed")
                    note("Connection failed: ${conn.closeReason}")
                    ready.complete(false); incoming.close()
                }
            }
        )
        conn = Conn(ws, incoming, ready)
        ws.send(setup.toString())
        return conn
    }

    internal fun setupJson(model: String, system: String, voiceName: String?, tools: List<com.masterchief.v2.ai.ToolSpec>?, lite: Boolean) = buildJsonObject {
        put("setup", buildJsonObject {
            put("model", "models/$model")
            put("generationConfig", buildJsonObject {
                put("responseModalities", buildJsonArray { add(JsonPrimitive("AUDIO")) })
                if (voiceName != null) put("speechConfig", buildJsonObject {
                    put("voiceConfig", buildJsonObject { put("prebuiltVoiceConfig", buildJsonObject { put("voiceName", voiceName) }) })
                })
            })
            put("systemInstruction", buildJsonObject { put("parts", buildJsonArray { add(buildJsonObject { put("text", system) }) }) })
            if (!lite && !tools.isNullOrEmpty()) put("tools", buildJsonArray {
                add(buildJsonObject {
                    put("functionDeclarations", buildJsonArray {
                        tools.forEach { t ->
                            add(buildJsonObject {
                                put("name", t.name); put("description", t.description.take(400))
                                val props = t.parameters["properties"] as? JsonObject
                                if (props != null && props.isNotEmpty()) put("parameters", t.parameters)
                            })
                        }
                    })
                })
            })
            put("inputAudioTranscription", buildJsonObject { })
            put("outputAudioTranscription", buildJsonObject { })
            if (!lite) put("contextWindowCompression", buildJsonObject { put("slidingWindow", buildJsonObject { }) })
        })
    }

    private suspend fun systemFor(context: Context, persona: Persona): String {
        val app = SpartanApp.instance
        val name = if (persona == Persona.CORTANA) "Cortana" else "Chief"
        val memory = withContext(Dispatchers.IO) { runCatching { com.masterchief.v2.memory.MemoryStore.contextFor(context, "") }.getOrDefault("") } +
            runCatching { com.masterchief.v2.skills.Skills.context(context) }.getOrDefault("")
        val recent = app.conversation.recent(persona, 12).joinToString("\n") { (if (it.fromUser) "User: " else "$name: ") + it.text.take(400) }
        return (if (persona == Persona.CORTANA) Personas.cortana(memory) else Personas.chief(memory)) +
            "\n\nLIVE VOICE CONVERSATION: you are talking out loud with the user in real time. Speak naturally and briefly, " +
            "like a person on a call — no markdown, lists, emojis or links read out. The user may cut in while you talk; that's " +
            "normal, just respond to what they said. Use your tools whenever they help, and say in a few words what you're doing " +
            "if it will take a moment. Anything that sends a message, pays or deletes still needs the user's approval card. " +
            "If they say goodbye or that's all, sign off in a few words." +
            (if (recent.isNotBlank()) "\n\nRecent conversation:\n$recent" else "")
    }

    // ---------------------------------------------------------------- a conversation

    private enum class Outcome { RAN, NO_CONNECT, NO_MIC, NO_RESPONSE }

    /**
     * Runs one live conversation until the user goes quiet, says goodbye, or [end] is called.
     * Returns false if it couldn't connect, the mic didn't work, or Gemini didn't respond to the user's voice —
     * then the caller carries straight on with the standard way of listening.
     */
    suspend fun converse(context: Context, persona: Persona, settings: VoiceSettings, ui: Ui): Boolean {
        val app = SpartanApp.instance
        val key = app.settings.current().geminiKey
        if (key.isBlank()) return false
        hushed = false
        endRequested = false
        synchronized(logLines) { logLines.clear(); _log.value = "" }
        ui.status("Connecting…")
        val system = systemFor(context, persona)
        val kit = app.conversation.toolKit()
        val voiceName = liveVoice(persona, settings)
        val prefs = context.getSharedPreferences(PREFS, 0)
        val recent = 30 * 60_000L
        val fullFailed = System.currentTimeMillis() - prefs.getLong("full_failed_at", 0) < recent
        val coreFailed = System.currentTimeMillis() - prefs.getLong("core_failed_at", 0) < recent
        val core = kit?.first?.filter { it.name in CORE_TOOLS }
        // Every way of getting a live conversation going, most capable first: each model with all the phone tools,
        // then the core tools (screen control, apps, messages…), then none; then the model's own default voice.
        // A setup that failed is skipped for half an hour only: phone control is always tried again after that.
        data class Try(val model: String, val tools: List<com.masterchief.v2.ai.ToolSpec>?, val tier: String, val voice: String?)
        val plan = ArrayDeque<Try>()
        val models = if (settings.liveModel.isNotBlank()) listOf(settings.liveModel) else candidates(context, key).take(2)
        for (m in models) {
            if (!fullFailed) plan += Try(m, kit?.first, "full", voiceName)
            if (!coreFailed && !core.isNullOrEmpty()) plan += Try(m, core, "core", voiceName)
            plan += Try(m, null, "none", voiceName)
            plan += Try(m, null, "none", null)
        }
        var netRetried = false
        var why = ""
        while (plan.isNotEmpty() && !endRequested) {
            val t = plan.removeFirst()
            val lite = t.tier == "none"
            note("Model: ${t.model}" + when (t.tier) { "none" -> " · WITHOUT phone control"; "core" -> " · core phone tools (${t.tools?.size})"; else -> " · all phone tools (${t.tools?.size})" } +
                (if (t.voice == null) " · default voice" else " · voice ${t.voice}"))
            if (lite) ui.status("Live without phone control — I can talk, but can't operate the phone")
            val sys = if (lite) system + NO_TOOLS_RULES else system + TOOL_RULES
            val out = session(context, persona, settings, ui, key, setupJson(t.model, sys, t.voice, t.tools, lite), kit, lite)
            if (out == Outcome.NO_CONNECT && !lite) prefs.edit().putLong("${t.tier}_failed_at", System.currentTimeMillis()).apply()
            when (out) {
                Outcome.RAN -> {
                    markGood(context, t.model)
                    return true
                }
                Outcome.NO_MIC -> { failed(context, "the microphone gave no sound"); return false }
                Outcome.NO_RESPONSE -> {
                    strike(context, t.model)
                    why = "Gemini (${t.model}) didn't respond to your voice"
                    // the next model gets a fresh start; the user is asked to say it again
                    plan.removeAll { it.model == t.model }
                    if (plan.isNotEmpty()) ui.status("Switching to another model — please say that again")
                }
                Outcome.NO_CONNECT -> {
                    if (isNetwork(lastError)) {
                        // the phone couldn't reach Google (signal drop, network switch): not Gemini's fault
                        if (!netRetried) {
                            netRetried = true
                            note("Couldn't reach Google — retrying in a moment…")
                            ui.status("Connection hiccup — retrying…")
                            delay(1500)
                            plan.addFirst(t)
                            continue
                        }
                        lastError = "the phone couldn't reach Google's servers (${lastError.take(80)}). Check the internet connection, " +
                            "and that Spartan OS is allowed to use mobile data and Wi-Fi (Settings → Apps → Spartan OS → Data usage)."
                        return false                      // no pause: the next try goes live again
                    }
                    why = lastError.ifBlank { "Gemini Live didn't accept the connection" }
                }
            }
        }
        if (endRequested) return true
        failed(context, why.ifBlank { "Gemini Live couldn't start" })
        return false
    }

    private suspend fun session(
        context: Context, persona: Persona, settings: VoiceSettings, ui: Ui, key: String, setup: JsonObject,
        kit: Pair<List<com.masterchief.v2.ai.ToolSpec>, com.masterchief.v2.ai.ToolExecutor>?, lite: Boolean,
    ): Outcome = coroutineScope {
        val app = SpartanApp.instance
        val conn = connect(key, setup)
        val ws = conn.ws
        val incoming = conn.incoming

        // the microphone starts at once; anything said while connecting is sent as soon as it's ready
        val out = Player()
        player = out
        val pending = ArrayList<String>()
        val connected = java.util.concurrent.atomic.AtomicBoolean(false)
        val micState = CompletableDeferred<Boolean>()
        var lastActivity = System.currentTimeMillis()
        var voicedMs = 0L
        var firstVoice = 0L
        var micPeak = 0f
        // "Answer only my voice": every sentence is checked against the voiceprint, not just the wake word
        val ignoring = java.util.concurrent.atomic.AtomicBoolean(false)
        val gate = runCatching { VoicePrint.lockFor(context, app.settings.current().security) }.getOrNull()?.let { SpeakerGate(context, it, this) }
        gate?.onStranger = { pct, need ->
            ignoring.set(true)
            out.flush()
            note("Ignored a voice that isn't yours (match $pct%, needs $need%)")
            ui.status("Ignored a voice that isn't yours")
            ui.user("")
        }
        gate?.onMatch = { ignoring.set(false); ui.status("") }
        gate?.onNewSentence = { msSinceStranger -> if (msSinceStranger > 4000) ignoring.set(false) }
        if (gate != null) note("Answering only your voice")
        val mic = launch(Dispatchers.IO) {
            try { micLoop(out, micState, source = micSource(context), gate = gate, onChunk = { msg ->
                if (connected.get()) ws.send(msg) else synchronized(pending) { if (connected.get()) ws.send(msg) else if (pending.size < 200) pending += msg }
            }, onLevel = { level ->
                micPeak = maxOf(micPeak, level)
                if (level > 0.012f) lastActivity = System.currentTimeMillis()
                if (level > 0.02f && connected.get()) { voicedMs += 50; if (firstVoice == 0L) firstVoice = System.currentTimeMillis() }
            }) } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                note("Microphone error: ${e.message}")
                micState.complete(false)
            }
        }
        if (micState.await() != true) {
            note("Microphone couldn't start")
            mic.cancel(); out.release(); player = null; ws.cancel()
            return@coroutineScope Outcome.NO_MIC
        }
        note("Microphone on")

        val ok = withTimeoutOrNull(10_000) { conn.ready.await() } == true
        if (!ok) {
            if (conn.closeReason.isBlank()) note("No answer to the setup within 10 s")
            lastError = conn.closeReason.ifBlank { "Gemini Live didn't answer" }
            mic.cancel(); out.release(); player = null; ws.cancel()
            return@coroutineScope Outcome.NO_CONNECT
        }
        synchronized(pending) {
            note("Sending ${pending.size * 50} ms of speech said while connecting")
            pending.forEach { ws.send(it) }; pending.clear(); connected.set(true)
        }
        lastError = ""
        ui.status("")

        val started = System.currentTimeMillis()
        val idleMs = maxOf(6_000L, settings.followUpSeconds * 1000L)
        var toolsRunning = 0
        var goodbye = false
        var goAway = false
        var heardAnything = false
        var serverHeard = false
        var noResponse = false
        var micChecked = false
        var phase = Phase.LISTENING
        val userBuf = StringBuilder()
        val replyBuf = StringBuilder()
        val cancelled = HashSet<String>()
        var toolsThisTurn = false
        var corrected = false
        ui.phase(Phase.LISTENING)

        // The model sometimes SAYS a tool call as text ("call:open_app{app_name:"Settings"}") instead of making one.
        // Run the real tool for it, so the phone actually does it, and tell the model the result.
        val ranText = HashSet<String>()
        fun spokenCall() {
            val m = SPOKEN_CALL.find(replyBuf) ?: return
            val raw = m.value
            if (!ranText.add(raw)) return
            out.flush()
            replyBuf.replace(m.range.first, m.range.last + 1, "")
            val k = kit ?: return
            val spec = k.first.firstOrNull { it.name == m.groupValues[1] }
            if (spec == null) { note("Said an unknown tool as text: $raw"); return }
            val args = spokenArgs(m.groupValues[2], spec)
            toolsThisTurn = true
            toolsRunning++
            note("Said a tool call as text — running it for real: ${spec.name} $args")
            com.masterchief.v2.screen.Mission.step("Running ${spec.name.replace('_', ' ')}")
            launch {
                try {
                    val result = runCatching { k.second(spec.name, args) }.getOrElse { "Failed: ${it.message}" }
                    ws.send(buildJsonObject {
                        put("clientContent", buildJsonObject {
                            put("turns", buildJsonArray { add(buildJsonObject { put("role", "user"); put("parts", buildJsonArray {
                                add(buildJsonObject { put("text", "(System: the tool ${spec.name} was run for you. Result: ${result.take(4000)}\n" +
                                    "Tell the user briefly what the result says. Use real tool calls from now on, never write them as text.)") })
                            }) }) })
                            put("turnComplete", true)
                        })
                    }.toString())
                } finally {
                    toolsRunning--
                    lastActivity = System.currentTimeMillis()
                }
            }
        }

        fun commit(interrupted: Boolean) {
            val u = userBuf.toString().trim()
            val r = replyBuf.toString().trim()
            userBuf.setLength(0); replyBuf.setLength(0)
            // someone else was talking: not part of the conversation
            if (ignoring.getAndSet(false)) { ui.reply(""); return }
            if (u.isBlank() && r.isBlank()) return
            heardAnything = true
            app.conversation.record(persona, u, if (interrupted && r.isNotBlank()) "$r …" else r, "Gemini Live")
            if (u.isNotBlank() && BargeIn.isGoodbye(u)) goodbye = true
            // each spoken request that operated the phone ends its own mission panel, rather than at the end of the call
            if (com.masterchief.v2.screen.Mission.active) {
                com.masterchief.v2.screen.Mission.end(r.ifBlank { "Done." })
                com.masterchief.v2.screen.Mission.begin()
            }
        }

        val watchdog = launch {
            while (isActive) {
                delay(200)
                val now = System.currentTimeMillis()
                if (!micChecked && now - started > 3000) {
                    micChecked = true
                    note("Mic loudest so far: ${"%.3f".format(micPeak)}" + if (micPeak < 0.003f) " (almost silent — another app may be holding the mic)" else "")
                }
                // the user has clearly been talking, but Gemini hasn't reacted at all: don't leave them talking to nothing
                if (!serverHeard && firstVoice > 0 && voicedMs >= 2500 && now - firstVoice > 12_000) {
                    note("Heard ${voicedMs} ms of your voice but Gemini sent nothing back")
                    noResponse = true
                    ws.close(1000, "no response"); incoming.close(); break
                }
                if (out.playing || toolsRunning > 0) lastActivity = now
                val p = when { out.playing -> Phase.SPEAKING; toolsRunning > 0 -> Phase.THINKING; else -> Phase.LISTENING }
                if (p != phase) { phase = p; ui.phase(p) }
                val idle = now - lastActivity > (if (heardAnything) idleMs else 9_000L)
                val done = endRequested || idle || now - started > 14 * 60_000L ||
                    ((goodbye || goAway) && !out.playing && toolsRunning == 0)
                if (done) { ws.close(1000, "done"); incoming.close(); break }
            }
        }

        try {
            com.masterchief.v2.screen.Mission.begin()
            for (o in incoming) {
                (o["serverContent"] as? JsonObject)?.let { sc ->
                    if (!serverHeard) { serverHeard = true; note("Gemini is responding ✓") }
                    (sc["inputTranscription"] as? JsonObject)?.str("text")?.let {
                        userBuf.append(it); lastActivity = System.currentTimeMillis(); if (!ignoring.get()) ui.user(userBuf.toString().trim())
                    }
                    (sc["outputTranscription"] as? JsonObject)?.str("text")?.let {
                        replyBuf.append(it)
                        spokenCall()
                        if (!ignoring.get()) ui.reply(shown(replyBuf))
                    }
                    ((sc["modelTurn"] as? JsonObject)?.get("parts") as? JsonArray)?.forEach { part ->
                        val po = part as? JsonObject ?: return@forEach
                        po.str("text")?.let { if (sc["outputTranscription"] == null) { replyBuf.append(it); spokenCall(); ui.reply(shown(replyBuf)) } }
                        val inline = po["inlineData"] as? JsonObject ?: return@forEach
                        val data = inline.str("data") ?: return@forEach
                        val rate = inline.str("mimeType")?.let { Regex("rate=(\\d+)").find(it)?.groupValues?.get(1)?.toIntOrNull() } ?: 24000
                        if (!hushed && !endRequested && !ignoring.get()) out.play(Base64.decode(data, Base64.DEFAULT), rate)
                        lastActivity = System.currentTimeMillis()
                    }
                    if ((sc["interrupted"] as? JsonPrimitive)?.booleanOrNull == true) {
                        out.flush()                      // the user cut in: stop speaking at once
                        commit(interrupted = true)
                        hushed = false
                    }
                    if ((sc["turnComplete"] as? JsonPrimitive)?.booleanOrNull == true) {
                        // said it did something on the phone, but no tool ran: nothing happened. Make it correct itself
                        // (and with tools, actually do it) instead of leaving the user believing it.
                        val claimed = replyBuf.toString()
                        if (!toolsThisTurn && !corrected && claimed.isNotBlank() && CLAIM.containsMatchIn(claimed)) {
                            corrected = true
                            note("Said it acted without using a tool: “${claimed.take(80)}” — asking it to correct itself")
                            val fix = if (lite) "(System note: you have no phone tools in this call, so nothing you just described happened. " +
                                "Tell the user in one short sentence that you couldn't do it here, and that they can ask in the chat.)"
                            else "(System note: you did not call any tool, so nothing you just described happened on the phone. " +
                                "Say \"sorry, doing it now\" and actually do it with the tools, then report what the tool result says.)"
                            ws.send(buildJsonObject {
                                put("clientContent", buildJsonObject {
                                    put("turns", buildJsonArray { add(buildJsonObject { put("role", "user"); put("parts", buildJsonArray { add(buildJsonObject { put("text", fix) }) }) }) })
                                    put("turnComplete", true)
                                })
                            }.toString())
                        } else if (toolsThisTurn || !CLAIM.containsMatchIn(claimed)) corrected = false
                        toolsThisTurn = false
                        commit(interrupted = hushed)
                        hushed = false
                    }
                }
                (o["toolCall"] as? JsonObject)?.let { tc ->
                    serverHeard = true
                    val calls = (tc["functionCalls"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                    if (calls.isNotEmpty()) toolsThisTurn = true
                    if (calls.isNotEmpty() && kit != null) {
                        note("Using tools: " + calls.joinToString { it.str("name").orEmpty() })
                        toolsRunning++
                        launch {
                            try {
                                val responses = calls.map { fc ->
                                    val id = fc.str("id")
                                    val fn = fc.str("name").orEmpty()
                                    val args = fc["args"] as? JsonObject ?: JsonObject(emptyMap())
                                    app.sounds.play(com.masterchief.v2.sound.Sfx.SCAN, 0.3f)
                                    val result = runCatching { kit.second(fn, args) }.getOrElse { "Failed: ${it.message}" }
                                    buildJsonObject {
                                        if (id != null) put("id", id)
                                        put("name", fn)
                                        put("response", buildJsonObject { put("result", result.take(12_000)) })
                                    }.takeIf { id == null || id !in cancelled }
                                }.filterNotNull()
                                if (responses.isNotEmpty()) {
                                    ws.send(buildJsonObject {
                                        put("toolResponse", buildJsonObject { put("functionResponses", JsonArray(responses)) })
                                    }.toString())
                                }
                            } finally {
                                toolsRunning--
                                lastActivity = System.currentTimeMillis()
                            }
                        }
                    }
                }
                (o["toolCallCancellation"] as? JsonObject)?.let { c ->
                    (c["ids"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.let { cancelled += it }
                }
                if (o.containsKey("goAway")) { goAway = true; note("Gemini asked to end the session soon") }
            }
            commit(interrupted = false)
        } finally {
            watchdog.cancel()
            mic.cancel()
            ws.close(1000, "done")
            out.release()
            player = null
            com.masterchief.v2.screen.Mission.end("")
        }
        if (!heardAnything && !noResponse && conn.closeReason.isNotBlank() && !conn.closeReason.startsWith("1000")) lastError = conn.closeReason
        when {
            noResponse -> Outcome.NO_RESPONSE
            // closed by Gemini before anything happened (e.g. it rejected the tools): worth the simpler setup
            !serverHeard && !heardAnything && conn.closeReason.isNotBlank() && !conn.closeReason.startsWith("1000") && !lite && !endRequested -> Outcome.NO_CONNECT
            else -> Outcome.RAN
        }
    }

    /** The voice each character speaks with in live conversation. */
    fun liveVoice(persona: Persona, s: VoiceSettings) =
        if (persona == Persona.CORTANA) s.cortanaLive.ifBlank { s.cortanaNeural } else s.chiefLive.ifBlank { s.chiefNeural }

    @Volatile private var previewing = false

    /** Plays a short line in [voiceName] through the live model, so the user can pick a live voice by ear. */
    suspend fun preview(context: Context, persona: Persona, voiceName: String): String {
        val key = SpartanApp.instance.settings.current().geminiKey
        if (key.isBlank()) return "Needs a Gemini key."
        if (previewing) return ""
        previewing = true
        val name = if (persona == Persona.CORTANA) "Cortana" else "Master Chief"
        val model = model(context, key)
        val conn = connect(key, setupJson(model, "You are $name. Say the line you are given, exactly, in character.", voiceName, null, lite = true))
        val out = Player()
        try {
            if (withTimeoutOrNull(10_000) { conn.ready.await() } != true) return "Couldn't reach Gemini Live: ${conn.closeReason.take(120)}"
            conn.ws.send("""{"realtimeInput":{"text":"Say exactly: Hi, I'm $name. This is how I'll sound when we talk live."}}""")
            var got = false
            withTimeoutOrNull(12_000) {
                for (o in conn.incoming) {
                    val sc = o["serverContent"] as? JsonObject ?: continue
                    ((sc["modelTurn"] as? JsonObject)?.get("parts") as? JsonArray)?.forEach { part ->
                        val inline = (part as? JsonObject)?.get("inlineData") as? JsonObject ?: return@forEach
                        val data = inline.str("data") ?: return@forEach
                        val rate = inline.str("mimeType")?.let { Regex("rate=(\\d+)").find(it)?.groupValues?.get(1)?.toIntOrNull() } ?: 24000
                        out.play(Base64.decode(data, Base64.DEFAULT), rate); got = true
                    }
                    if ((sc["turnComplete"] as? JsonPrimitive)?.booleanOrNull == true) break
                }
            }
            withTimeoutOrNull(15_000) { while (out.playing) delay(100) }
            return if (got) "" else "No sound came back: ${conn.closeReason.take(120)}"
        } finally {
            conn.ws.close(1000, "preview done")
            out.release()
            previewing = false
        }
    }

    // ---------------------------------------------------------------- self-test

    /**
     * Checks each step of live conversation and reports it: key, model, setup (with and without tools), a spoken
     * reply to a typed prompt, and the microphone. Doesn't need the user to say anything.
     */
    suspend fun selfTest(context: Context, onStatus: (String) -> Unit): String {
        val app = SpartanApp.instance
        val sb = StringBuilder()
        fun line(s: String) { sb.append(s).append('\n'); onStatus(sb.toString().trim()) }
        val key = app.settings.current().geminiKey
        if (key.isBlank()) return "✗ No Gemini API key (Systems → AI Providers)."
        line("✓ Gemini key present")
        val reach = runCatching { Http.get(MODELS, mapOf("x-goog-api-key" to key)) }.exceptionOrNull()
        if (reach != null) {
            line("✗ Can't reach Google's Gemini server: ${reach.message?.take(160)}")
            line(if (isNetwork(reach.message ?: "")) "→ The phone isn't getting through to the internet from Spartan OS. Check the connection, and Settings → Apps → Spartan OS → Data usage (allow mobile data and Wi-Fi). If you use Private DNS or a VPN / ad-blocker, try turning it off."
                 else "→ Google refused the key or the request (see the message above).")
            return sb.toString().trim()
        }
        line("✓ Gemini server reachable")
        retryNow(context)
        val settings = app.settings.current().voice
        val kit = app.conversation.toolKit()
        val models = candidates(context, key)
        line("Conversation models available: " + models.take(4).joinToString(", "))
        var working: String? = null
        modelLoop@ for (model in models.take(3)) {
            line("Trying $model…")
            for (lite in listOf(false, true)) {
                val label = if (lite) "simple setup (no tools)" else "full setup (${kit?.first?.size ?: 0} tools)"
                val conn = connect(key, setupJson(model, "You are a helpful assistant. Answer in one short sentence.", settings.cortanaNeural, kit?.first, lite))
                val ok = withTimeoutOrNull(12_000) { conn.ready.await() } == true
                if (!ok) {
                    line("  ✗ $label rejected: ${conn.closeReason.ifBlank { "no answer in 12 s" }.take(160)}")
                    conn.ws.cancel()
                    continue
                }
                var audioBytes = 0
                val said = StringBuilder()
                suspend fun waitReply(ms: Long): Boolean = withTimeoutOrNull(ms) {
                    for (o in conn.incoming) {
                        val sc = o["serverContent"] as? JsonObject ?: continue
                        (sc["outputTranscription"] as? JsonObject)?.str("text")?.let { said.append(it) }
                        ((sc["modelTurn"] as? JsonObject)?.get("parts") as? JsonArray)?.forEach { p ->
                            ((p as? JsonObject)?.get("inlineData") as? JsonObject)?.str("data")?.let { audioBytes += it.length * 3 / 4 }
                        }
                        if ((sc["turnComplete"] as? JsonPrimitive)?.booleanOrNull == true) return@withTimeoutOrNull true
                    }
                    false
                } == true
                conn.ws.send("""{"realtimeInput":{"text":"Say: live conversation is working."}}""")
                var replied = waitReply(10_000) && audioBytes > 0
                if (!replied && conn.closeReason.isBlank()) {
                    conn.ws.send("""{"clientContent":{"turns":[{"role":"user","parts":[{"text":"Say: live conversation is working."}]}],"turnComplete":true}}""")
                    replied = waitReply(10_000) && audioBytes > 0
                }
                conn.ws.close(1000, "test done")
                if (replied) {
                    line("  ✓ $label: spoken reply (${"%.1f".format(audioBytes / 48_000.0)} s)" + (if (said.isNotBlank()) " “${said.toString().trim()}”" else ""))
                    context.getSharedPreferences(PREFS, 0).edit().apply {
                        if (!lite) remove("full_failed_at").remove("core_failed_at") else putLong("full_failed_at", System.currentTimeMillis())
                    }.apply()
                    if (lite) line("  ⚠ Only the setup WITHOUT phone tools worked: in live calls Cortana and Chief can talk but not operate the phone")
                    markGood(context, model)
                    working = model
                    break@modelLoop
                }
                line("  ✗ $label: no spoken reply" + (if (conn.closeReason.isNotBlank()) " — ${conn.closeReason.take(160)}" else ""))
                if (conn.closeReason.contains("only audio", ignoreCase = true) || conn.closeReason.contains("not supported", ignoreCase = true)) {
                    markBad(context, model)
                    continue@modelLoop
                }
            }
        }
        line(if (working != null) "✓ Live conversation will use $working" else "✗ No live model replied — the standard way of listening will be used")

        // the microphone, the way live conversation opens it; if that's silent, the phone's other speech input
        val sources = listOf(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION to "call mic (with echo cancelling)",
            MediaRecorder.AudioSource.VOICE_RECOGNITION to "speech mic",
            MediaRecorder.AudioSource.MIC to "plain mic",
        )
        app.sounds.play(com.masterchief.v2.sound.Sfx.WAKE)
        for ((src, label) in sources) {
            val micState = CompletableDeferred<Boolean>()
            var peak = 0f
            var micOk = false
            val out = Player()
            coroutineScope {
                val job = launch(Dispatchers.IO) {
                    try { micLoop(out, micState, source = src, onChunk = {}, onLevel = { peak = maxOf(peak, it) }) }
                    catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; micState.complete(false) }
                }
                micOk = micState.await()
                if (micOk) {
                    for (left in 5 downTo 1) {
                        onStatus(sb.toString().trim() + "\n🎙 MICROPHONE TEST ($label): talk now — count to five out loud… $left")
                        delay(1000)
                    }
                }
                job.cancel()
            }
            out.release()
            if (!micOk) { line("✗ $label couldn't start"); continue }
            val heard = peak >= 0.003f
            line("Microphone ($label) loudest: ${"%.3f".format(peak)} " + if (heard) "✓" else "✗ silent")
            if (heard) {
                context.getSharedPreferences(PREFS, 0).edit().putInt("mic", src).apply()
                if (src != MediaRecorder.AudioSource.VOICE_COMMUNICATION) line("→ Live conversation will use the $label")
                break
            }
        }
        return sb.toString().trim()
    }

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull

    // ---------------------------------------------------------------- microphone

    /**
     * Streams the microphone with the phone's echo cancelling (so her own voice isn't sent back). While she speaks,
     * a quiet residue of her voice is replaced by silence, so she doesn't interrupt herself; the user's own voice
     * still gets through.
     */
    @SuppressLint("MissingPermission")
    private suspend fun micLoop(
        out: Player, started: CompletableDeferred<Boolean>, onChunk: (String) -> Unit, onLevel: (Float) -> Unit,
        source: Int = MediaRecorder.AudioSource.VOICE_COMMUNICATION,
        gate: SpeakerGate? = null,
    ) = coroutineScope {
        val minBuf = AudioRecord.getMinBufferSize(IN_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        var ar = AudioRecord(source, IN_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, IN_RATE))
        if (ar.state != AudioRecord.STATE_INITIALIZED) {
            ar.release()
            ar = AudioRecord(MediaRecorder.AudioSource.MIC, IN_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, IN_RATE))
            if (ar.state != AudioRecord.STATE_INITIALIZED) { ar.release(); started.complete(false); return@coroutineScope }
        }
        val aec = if (source == MediaRecorder.AudioSource.VOICE_COMMUNICATION && AcousticEchoCanceler.isAvailable()) runCatching { AcousticEchoCanceler.create(ar.audioSessionId)?.apply { enabled = true } }.getOrNull() else null
        val buf = ShortArray(CHUNK)
        val bytes = ByteArray(CHUNK * 2)
        val silence = Base64.encodeToString(ByteArray(CHUNK * 2), Base64.NO_WRAP)
        var echo = 0f
        var openUntil = 0L
        try {
            ar.startRecording()
            started.complete(ar.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            while (isActive) {
                val n = ar.read(buf, 0, CHUNK)
                if (n < 0) break
                if (n == 0) continue
                var s = 0.0
                for (i in 0 until n) { val v = buf[i] / 32768.0; s += v * v }
                val level = sqrt(s / n).toFloat()
                val now = System.currentTimeMillis()
                val open = if (out.playing) {
                    val g = maxOf(0.01f, echo * 2.2f)
                    if (level > g) openUntil = now + 1200 else echo = if (echo == 0f) level else echo * 0.9f + level * 0.1f
                    now < openUntil
                } else true
                // a voice that isn't the user's is not sent (and doesn't count as the user talking)
                val send = open && (gate?.allow(buf, n, level) ?: true)
                onLevel(if (open && !send) 0f else level)
                if (!send) { onChunk(msg(silence)); continue }
                for (i in 0 until n) { bytes[2 * i] = (buf[i].toInt() and 255).toByte(); bytes[2 * i + 1] = (buf[i].toInt() shr 8 and 255).toByte() }
                onChunk(msg(Base64.encodeToString(bytes, 0, n * 2, Base64.NO_WRAP)))
            }
        } finally {
            started.complete(false)
            runCatching { ar.stop() }
            ar.release()
            runCatching { aec?.release() }
        }
    }

    /**
     * "Answer only my voice" during a live conversation. The microphone is split into sentences (a pause of 0.7 s
     * ends one); each sentence is checked against the voiceprint once it has 1.5 s of speech, or when it ends if it
     * is shorter (at least 0.8 s: anything shorter, like "yes" or "stop", is too short to check and goes through).
     * When a sentence is someone else's, the rest of it is replaced by silence and [onStranger] runs.
     */
    class SpeakerGate(
        private val context: Context, private val lock: VoicePrint.Lock, private val scope: kotlinx.coroutines.CoroutineScope,
    ) {
        var onStranger: (pct: Int, need: Int) -> Unit = { _, _ -> }
        var onMatch: () -> Unit = {}
        @Volatile var onNewSentence: (msSinceStranger: Long) -> Unit = {}
        private val seg = ShortArray(IN_RATE * 4)
        private var len = 0
        private var quietMs = END_MS
        private var id = 0
        private var asked = false
        @Volatile private var stranger = -1
        @Volatile private var strangerAt = 0L

        /** One 50 ms chunk of microphone audio: true when it may be sent. Called from the microphone thread only. */
        fun allow(buf: ShortArray, n: Int, level: Float): Boolean {
            if (level > 0.02f) {
                if (quietMs >= END_MS) {
                    id++; len = 0; asked = false
                    onNewSentence(if (strangerAt == 0L) Long.MAX_VALUE else System.currentTimeMillis() - strangerAt)
                }
                quietMs = 0
                if (len + n <= seg.size) { System.arraycopy(buf, 0, seg, len, n); len += n }
                if (!asked && len >= IN_RATE * 3 / 2) { asked = true; check(id, seg.copyOf(len)) }
            } else if (quietMs < END_MS) {
                quietMs += 50
                if (quietMs >= END_MS && !asked && len >= IN_RATE * 4 / 5) { asked = true; check(id, seg.copyOf(len)) }
            }
            return stranger != id
        }

        private fun check(sentence: Int, clip: ShortArray) {
            scope.launch(Dispatchers.Default) {
                val v = runCatching { VoicePrint.embed(context, clip, clip.size) }.getOrNull() ?: return@launch
                val (d, lim) = lock.check(v)
                if (d > lim) {
                    stranger = sentence
                    strangerAt = System.currentTimeMillis()
                }
                withContext(Dispatchers.Main) {
                    if (d > lim) onStranger(((1 - d) * 100).toInt().coerceIn(0, 100), ((1 - lim) * 100).toInt().coerceIn(0, 100))
                    else onMatch()
                }
            }
        }

        private companion object { const val END_MS = 700 }
    }

    /** The microphone input that gives sound on this phone (the self-test switches it if the first is silent). */
    private fun micSource(c: Context) = c.getSharedPreferences(PREFS, 0).getInt("mic", MediaRecorder.AudioSource.VOICE_COMMUNICATION)

    private fun msg(b64: String) = """{"realtimeInput":{"audio":{"data":"$b64","mimeType":"audio/pcm;rate=$IN_RATE"}}}"""

    // ---------------------------------------------------------------- her voice

    /** Plays the streamed voice as it arrives; [flush] silences it instantly. */
    private class Player {
        private val q = LinkedBlockingQueue<Pair<ByteArray, Int>>()
        @Volatile private var track: AudioTrack? = null
        @Volatile private var rate = 0
        @Volatile private var gen = 0
        @Volatile private var endAt = 0L
        @Volatile private var running = true

        val playing: Boolean get() = q.isNotEmpty() || System.currentTimeMillis() < endAt

        private val thread = Thread {
            while (running) {
                val (b, r) = q.poll(100, TimeUnit.MILLISECONDS) ?: continue
                val my = gen
                val t = trackFor(r) ?: continue
                var off = 0
                val piece = r / 50 * 2                       // 20 ms
                while (off < b.size && running && my == gen) {
                    val len = minOf(piece, b.size - off)
                    val w = t.write(b, off, len)
                    if (w <= 0) break
                    off += w
                    val now = System.currentTimeMillis()
                    endAt = maxOf(endAt, now) + w * 1000L / (2L * r)
                }
            }
        }.apply { isDaemon = true; start() }

        private fun trackFor(r: Int): AudioTrack? {
            if (track != null && rate == r) return track
            track?.let { runCatching { it.stop() }; it.release() }
            val min = AudioTrack.getMinBufferSize(r, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val t = runCatching {
                AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(r).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(maxOf(min, r / 5 * 2))     // ~200 ms: small, so a cut-in stops her quickly
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            }.getOrNull() ?: return null
            t.play()
            track = t; rate = r
            return t
        }

        fun play(b: ByteArray, r: Int) { if (running) q.offer(b to r) }

        fun flush() {
            gen++
            q.clear()
            track?.let { runCatching { it.pause(); it.flush(); it.play() } }
            endAt = 0L
        }

        fun release() {
            running = false
            q.clear()
            track?.let { runCatching { it.pause(); it.flush(); it.stop() }; it.release() }
            track = null
        }
    }
}
