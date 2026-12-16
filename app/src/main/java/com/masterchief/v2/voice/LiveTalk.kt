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

    /** What the screen shows while a live conversation runs (always called on the caller's thread). */
    interface Ui {
        fun phase(p: Phase) {}
        fun user(text: String) {}
        fun reply(text: String) {}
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

    suspend fun usable(context: Context, settings: VoiceSettings): Boolean {
        if (!settings.liveVoice) return false
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false
        if (System.currentTimeMillis() < context.getSharedPreferences(PREFS, 0).getLong("cool", 0)) return false
        return runCatching { SpartanApp.instance.settings.current().geminiKey.isNotBlank() }.getOrDefault(false)
    }

    /** The newest model this key can hold a live conversation with (cached for 3 days). */
    private suspend fun model(c: Context, key: String): String {
        val p = c.getSharedPreferences(PREFS, 0)
        p.getString("model", null)?.let { if (System.currentTimeMillis() - p.getLong("model_t", 0) < 3 * 86_400_000L) return it }
        val names = runCatching {
            Http.get(MODELS, mapOf("x-goog-api-key" to key)).jsonObject["models"]!!.jsonArray.mapNotNull { m ->
                val o = m.jsonObject
                val name = (o["name"] as? JsonPrimitive)?.contentOrNull?.removePrefix("models/") ?: return@mapNotNull null
                val methods = o["supportedGenerationMethods"]?.jsonArray?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
                name.takeIf { "bidiGenerateContent" in methods && name.startsWith("gemini") }
            }
        }.getOrNull().orEmpty()
        fun ver(n: String) = Regex("gemini-(\\d+(?:\\.\\d+)?)").find(n)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
        val pick = names.sortedWith(
            compareByDescending<String> { ver(it) }
                .thenByDescending { it.contains("native-audio") || it.contains("live") }
                .thenBy { it.contains("exp") }
                .thenByDescending { it }
        ).firstOrNull() ?: return FALLBACK_MODEL
        p.edit().putString("model", pick).putLong("model_t", System.currentTimeMillis()).apply()
        return pick
    }

    private fun failed(c: Context, why: String) {
        lastError = why
        c.getSharedPreferences(PREFS, 0).edit().remove("model").putLong("cool", System.currentTimeMillis() + 10 * 60_000L).apply()
    }

    /**
     * Runs one live conversation until the user goes quiet, says goodbye, or [end] is called.
     * Returns false if it couldn't connect — then the caller uses the standard way of listening.
     */
    suspend fun converse(context: Context, persona: Persona, settings: VoiceSettings, ui: Ui): Boolean = coroutineScope {
        val app = SpartanApp.instance
        val key = app.settings.current().geminiKey
        if (key.isBlank()) return@coroutineScope false
        hushed = false
        endRequested = false
        val name = if (persona == Persona.CORTANA) "Cortana" else "Chief"
        val model = model(context, key)

        // ---- what she knows: character, memory, skills, the recent chat, every phone tool
        val memory = withContext(Dispatchers.IO) { runCatching { com.masterchief.v2.memory.MemoryStore.contextFor(context, "") }.getOrDefault("") } +
            runCatching { com.masterchief.v2.skills.Skills.context(context) }.getOrDefault("")
        val recent = app.conversation.recent(persona, 12).joinToString("\n") { (if (it.fromUser) "User: " else "$name: ") + it.text.take(400) }
        val system = (if (persona == Persona.CORTANA) Personas.cortana(memory) else Personas.chief(memory)) +
            "\n\nLIVE VOICE CONVERSATION: you are talking out loud with the user in real time. Speak naturally and briefly, " +
            "like a person on a call — no markdown, lists, emojis or links read out. The user may cut in while you talk; that's " +
            "normal, just respond to what they said. Use your tools whenever they help, and say in a few words what you're doing " +
            "if it will take a moment. Anything that sends a message, pays or deletes still needs the user's approval card. " +
            "If they say goodbye or that's all, sign off in a few words." +
            (if (recent.isNotBlank()) "\n\nRecent conversation:\n$recent" else "")
        val kit = app.conversation.toolKit()
        val voiceName = if (persona == Persona.CORTANA) settings.cortanaNeural else settings.chiefNeural

        val setup = buildJsonObject {
            put("setup", buildJsonObject {
                put("model", "models/$model")
                put("generationConfig", buildJsonObject {
                    put("responseModalities", buildJsonArray { add(JsonPrimitive("AUDIO")) })
                    put("speechConfig", buildJsonObject {
                        put("voiceConfig", buildJsonObject { put("prebuiltVoiceConfig", buildJsonObject { put("voiceName", voiceName) }) })
                    })
                })
                put("systemInstruction", buildJsonObject { put("parts", buildJsonArray { add(buildJsonObject { put("text", system) }) }) })
                if (kit != null) put("tools", buildJsonArray {
                    add(buildJsonObject {
                        put("functionDeclarations", buildJsonArray {
                            kit.first.forEach { t ->
                                add(buildJsonObject {
                                    put("name", t.name); put("description", t.description)
                                    val props = t.parameters["properties"] as? JsonObject
                                    if (props != null && props.isNotEmpty()) put("parameters", t.parameters)
                                })
                            }
                        })
                    })
                })
                put("inputAudioTranscription", buildJsonObject { })
                put("outputAudioTranscription", buildJsonObject { })
                put("contextWindowCompression", buildJsonObject { put("slidingWindow", buildJsonObject { }) })
            })
        }

        // ---- the connection
        val incoming = Channel<JsonObject>(Channel.UNLIMITED)
        val ready = CompletableDeferred<Boolean>()
        var closeReason = ""
        val client = Http.client.newBuilder().readTimeout(0, TimeUnit.SECONDS).pingInterval(15, TimeUnit.SECONDS).build()
        val ws = client.newWebSocket(
            Request.Builder().url(WS).header("x-goog-api-key", key).build(),
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val o = runCatching { Http.json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
                    if (o.containsKey("setupComplete")) ready.complete(true) else incoming.trySend(o)
                }
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) = onMessage(webSocket, bytes.utf8())
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    closeReason = "$code $reason".trim()
                    ready.complete(false); incoming.close()
                    webSocket.close(1000, null)
                }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { ready.complete(false); incoming.close() }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    closeReason = response?.let { "${it.code} ${it.message}" } ?: (t.message ?: "connection failed")
                    ready.complete(false); incoming.close()
                }
            }
        )
        ws.send(setup.toString())

        // ---- the microphone starts at once; anything said while connecting is sent as soon as it's ready
        val out = Player()
        player = out
        val pending = ArrayList<String>()
        val connected = java.util.concurrent.atomic.AtomicBoolean(false)
        var lastActivity = System.currentTimeMillis()
        var heardAnything = false
        val mic = launch(Dispatchers.IO) {
            micLoop(out, onChunk = { msg ->
                if (connected.get()) ws.send(msg) else synchronized(pending) { if (connected.get()) ws.send(msg) else if (pending.size < 200) pending += msg }
            }, onVoice = { lastActivity = System.currentTimeMillis() })
        }

        val ok = withTimeoutOrNull(9000) { ready.await() } == true
        if (!ok) {
            mic.cancel()
            out.release(); player = null
            ws.cancel()
            failed(context, closeReason.ifBlank { "Gemini Live didn't answer" })
            return@coroutineScope false
        }
        synchronized(pending) { pending.forEach { ws.send(it) }; pending.clear(); connected.set(true) }
        lastError = ""

        // ---- the conversation
        val started = System.currentTimeMillis()
        val idleMs = maxOf(6_000L, settings.followUpSeconds * 1000L)
        var toolsRunning = 0
        var goodbye = false
        var goAway = false
        var phase = Phase.LISTENING
        val userBuf = StringBuilder()
        val replyBuf = StringBuilder()
        val cancelled = HashSet<String>()
        ui.phase(Phase.LISTENING)

        fun commit(interrupted: Boolean) {
            val u = userBuf.toString().trim()
            val r = replyBuf.toString().trim()
            userBuf.setLength(0); replyBuf.setLength(0)
            if (u.isBlank() && r.isBlank()) return
            heardAnything = true
            app.conversation.record(persona, u, if (interrupted && r.isNotBlank()) "$r …" else r, "Gemini Live")
            if (u.isNotBlank() && BargeIn.isGoodbye(u)) goodbye = true
        }

        val watchdog = launch {
            while (isActive) {
                delay(200)
                val now = System.currentTimeMillis()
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
                    (sc["inputTranscription"] as? JsonObject)?.str("text")?.let {
                        userBuf.append(it); lastActivity = System.currentTimeMillis(); ui.user(userBuf.toString().trim())
                    }
                    (sc["outputTranscription"] as? JsonObject)?.str("text")?.let { replyBuf.append(it); ui.reply(replyBuf.toString().trim()) }
                    ((sc["modelTurn"] as? JsonObject)?.get("parts") as? JsonArray)?.forEach { part ->
                        val inline = (part as? JsonObject)?.get("inlineData") as? JsonObject ?: return@forEach
                        val data = inline.str("data") ?: return@forEach
                        val rate = inline.str("mimeType")?.let { Regex("rate=(\\d+)").find(it)?.groupValues?.get(1)?.toIntOrNull() } ?: 24000
                        if (!hushed && !endRequested) out.play(Base64.decode(data, Base64.DEFAULT), rate)
                        lastActivity = System.currentTimeMillis()
                    }
                    if ((sc["interrupted"] as? JsonPrimitive)?.booleanOrNull == true) {
                        out.flush()                      // the user cut in: stop speaking at once
                        commit(interrupted = true)
                        hushed = false
                    }
                    if ((sc["turnComplete"] as? JsonPrimitive)?.booleanOrNull == true) {
                        commit(interrupted = hushed)
                        hushed = false
                    }
                }
                (o["toolCall"] as? JsonObject)?.let { tc ->
                    val calls = (tc["functionCalls"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                    if (calls.isNotEmpty() && kit != null) {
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
                if (o.containsKey("goAway")) goAway = true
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
        if (!heardAnything && closeReason.isNotBlank() && !closeReason.startsWith("1000")) lastError = closeReason
        true
    }

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull

    // ---------------------------------------------------------------- microphone

    /**
     * Streams the microphone with the phone's echo cancelling (so her own voice isn't sent back). While she speaks,
     * a quiet residue of her voice is replaced by silence, so she doesn't interrupt herself; the user's own voice
     * still gets through.
     */
    @SuppressLint("MissingPermission")
    private suspend fun micLoop(out: Player, onChunk: (String) -> Unit, onVoice: () -> Unit) = coroutineScope {
        val minBuf = AudioRecord.getMinBufferSize(IN_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val ar = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, IN_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, IN_RATE))
        if (ar.state != AudioRecord.STATE_INITIALIZED) { ar.release(); return@coroutineScope }
        val aec = if (AcousticEchoCanceler.isAvailable()) runCatching { AcousticEchoCanceler.create(ar.audioSessionId)?.apply { enabled = true } }.getOrNull() else null
        val buf = ShortArray(CHUNK)
        val bytes = ByteArray(CHUNK * 2)
        val silence = Base64.encodeToString(ByteArray(CHUNK * 2), Base64.NO_WRAP)
        var echo = 0f
        var openUntil = 0L
        try {
            ar.startRecording()
            while (isActive) {
                val n = ar.read(buf, 0, CHUNK)
                if (n < 0) break
                if (n == 0) continue
                var s = 0.0
                for (i in 0 until n) { val v = buf[i] / 32768.0; s += v * v }
                val level = sqrt(s / n).toFloat()
                if (level > 0.012f) onVoice()
                val now = System.currentTimeMillis()
                val send = if (out.playing) {
                    val gate = maxOf(0.01f, echo * 2.2f)
                    if (level > gate) openUntil = now + 1200 else echo = if (echo == 0f) level else echo * 0.9f + level * 0.1f
                    now < openUntil
                } else true
                if (!send) { onChunk(msg(silence)); continue }
                for (i in 0 until n) { bytes[2 * i] = (buf[i].toInt() and 255).toByte(); bytes[2 * i + 1] = (buf[i].toInt() shr 8 and 255).toByte() }
                onChunk(msg(Base64.encodeToString(bytes, 0, n * 2, Base64.NO_WRAP)))
            }
        } finally {
            runCatching { ar.stop() }
            ar.release()
            runCatching { aec?.release() }
        }
    }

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
