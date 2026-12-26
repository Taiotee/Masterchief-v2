package com.masterchief.v2.local

import android.app.KeyguardManager
import android.content.Context
import android.os.Environment
import android.os.StatFs
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.ai.PhoneTools
import com.masterchief.v2.net.NetHealth
import com.masterchief.v2.net.NetRules
import com.masterchief.v2.phone.Apps
import com.masterchief.v2.phone.PhoneData
import com.masterchief.v2.screen.ScreenControl
import com.masterchief.v2.sound.Sfx
import com.masterchief.v2.voice.WakeWord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Recognizer
import java.text.SimpleDateFormat
import java.time.LocalDateTime
import java.util.Date
import java.util.Locale

/** Commands Spartan carries out by itself: at once when they are clear, and as the stand-in when there's no internet. */
internal object Offline {

    enum class Mode(val label: String, val what: String) {
        ALWAYS("Always", "Clear commands are done at once, without asking the AI. Everything else goes to the AI as usual."),
        NO_INTERNET("Only without internet", "The AI handles everything; Spartan steps in by itself only when there's no internet."),
        OFF("Off", "Spartan never acts without the AI."),
    }

    private fun prefs(c: Context) = c.getSharedPreferences("offline_commands", 0)
    private val _mode = MutableStateFlow<Mode?>(null)
    fun mode(c: Context): StateFlow<Mode?> {
        if (_mode.value == null) _mode.value = Mode.entries.firstOrNull { it.name == prefs(c).getString("mode", null) } ?: Mode.ALWAYS
        return _mode
    }
    fun setMode(c: Context, m: Mode) { prefs(c).edit().putString("mode", m.name).apply(); _mode.value = m }

    fun on(c: Context) = mode(c).value != Mode.OFF

    /** No internet at all. (A weak connection still gets the AI's answer, only later.) */
    fun noInternet(c: Context): Boolean =
        !NetHealth.online(c) || NetHealth.now.value.let { it.level == NetRules.Level.NONE && it.age < 60_000L }

    // ---------------------------------------------------------------- one command

    private const val FRESH = 3 * 60_000L
    /** Read back, waiting for the user's yes. */
    @Volatile private var pending: Reflex.Ask? = null
    @Volatile private var askedAt = 0L

    private fun waiting() = pending?.takeIf { System.currentTimeMillis() - askedAt < FRESH }
    fun asks(reply: String) = waiting()?.let { reply.trimEnd().endsWith(it.question) } == true
    /** Would these words answer the question that was just asked? */
    fun answeredBy(said: String) = waiting() != null && Reflex.yesNo(said) != null
    /** How long to keep listening after [reply]: a question always waits for its answer. */
    fun followUp(reply: String, seconds: Int) = when {
        asks(reply) -> maxOf(seconds, 10)
        reply == lastRefusal -> 0      // don't keep listening: every noise would bring the same answer again
        else -> seconds
    }

    @Volatile private var lastRefusal = ""
    @Volatile private var refusedAt = 0L
    /** Neither a known command nor something the AI on this phone understands. Explained once, then kept short. */
    fun refuse(said: String): String {
        val again = System.currentTimeMillis() - refusedAt < 10 * 60_000L
        refusedAt = System.currentTimeMillis()
        return (if (again) "I can't do “${said.take(60)}” without the internet." else "There's no internet, and I can't do “${said.take(80)}” without it. If that isn't what you said, call me and say it again. " +
            "Ask “what can you do offline?” to hear what still works.").also { lastRefusal = it }
    }

    /** Spartan's answer to [said] if it deals with it alone, or null to carry on as usual. [noAi]: the AI can't be reached. */
    suspend fun handle(c: Context, said: String, lastSaid: String, noAi: Boolean): String? = withContext(Dispatchers.Default) { answer(c, said, lastSaid, noAi) }

    private suspend fun answer(c: Context, said: String, lastSaid: String, noAi: Boolean): String? {
        val ask = waiting()
        pending = null
        if (ask != null && lastSaid.trimEnd().endsWith(ask.question)) when (Reflex.yesNo(said)) {
            true -> return run(c, ask.tool, ask.args).second
            false -> return "Okay, I've left it."
            null -> Unit
        }
        if (!on(c)) return null
        if (Reflex.saysWrong(said)) {
            val had = Learned.wrong(c)
            return if (noAi) (if (had) "Sorry. I won't do that for those words again." else "Sorry about that. Say it again, or tell me when the internet is back.") else null
        }
        if (!noAi && mode(c).value == Mode.NO_INTERNET) return null
        // a skill the user taught wins over a built-in command with the same words
        val k = LearnRules.key(said)
        com.masterchief.v2.skills.Skills.all(c).firstOrNull { s -> s.approved && k.isNotEmpty() && (LearnRules.key(s.trigger) == k || LearnRules.key(s.name) == k) }?.let { s ->
            return if (noAi) "“${s.name}” is one of your skills, and skills need the internet." else null
        }
        // the user's own words come first: they may mean something else by a name
        Learned.find(c, said, noAi)?.let { e ->
            val (ok, reply) = run(c, e.tool, e.args)
            if (ok || noAi) return reply
        }
        return when (val hit = Reflex.parse(said, LocalDateTime.now()) { Apps.all(c).map { it.label } }) {
            is Reflex.Do -> if (!hit.instant && !noAi) null else run(c, hit.tool, hit.args).let { (ok, reply) -> if (ok || noAi) reply else null }
            is Reflex.Ask -> if (!noAi) null else { pending = hit; askedAt = System.currentTimeMillis(); hit.question }
            is Reflex.Hint -> if (noAi) hit.text else null
            // other words for it: Spartan's own AI, only when the usual one can't be reached
            null -> if (!noAi) null else when (val guess = Brain.understand(c, said)) {
                is Reflex.Do -> run(c, guess.tool, guess.args).second
                is Reflex.Ask -> { pending = guess; askedAt = System.currentTimeMillis(); guess.question }
                else -> null
            }
        }
    }

    /** Does it, and says what really happened. First = it worked. */
    private suspend fun run(c: Context, tool: String, args: Map<String, String>): Pair<Boolean, String> = try {
        when (tool) {
            "help" -> true to Reflex.HELP
            "time" -> true to "It's ${SimpleDateFormat("h:mm a", Locale.US).format(Date()).lowercase()}."
            "date" -> true to "It's ${SimpleDateFormat("EEEE d MMMM yyyy", Locale.US).format(Date())}."
            "battery" -> Regex("Battery: (\\d+)%( \\(charging\\))?").find(PhoneData.device(c)).let { m ->
                if (m == null) false to "I couldn't read the battery." else true to "Battery is at ${m.groupValues[1]} percent${if (m.groupValues[2].isEmpty()) "" else ", and charging"}."
            }
            "storage" -> StatFs(Environment.getExternalStorageDirectory().path).let { true to "${PhoneData.size(it.availableBytes)} free of ${PhoneData.size(it.totalBytes)}." }
            "open_app" -> open(c, args["name"].orEmpty())
            "open_page" -> com.masterchief.v2.phone.OwnPages.open(c, args["page"].orEmpty()).also { if (it.first) SpartanApp.instance.sounds.play(Sfx.DONE, 0.55f) }
            "press" -> ScreenControl.instance?.let { s -> s.press(args["button"].orEmpty()).let { it to if (it) "Done." else "I couldn't do that." } }
                ?: (false to "I need screen control for that. Switch it on in Systems → Permissions & startup.")
            else -> {
                val r = PhoneTools.executor(c)(tool, JsonObject(args.mapValues { JsonPrimitive(it.value) }))
                val ok = !Reflex.failed(r)
                if (ok && tool in CHANGES) SpartanApp.instance.sounds.play(Sfx.DONE, 0.55f)
                ok to Reflex.plain(tool, r)
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false to "That didn't work: ${e.message ?: "unknown problem"}."
    }

    private val CHANGES = setOf("set_reminder", "set_alarm", "cancel_reminder", "run_routine", "set_brightness", "do_not_disturb")

    /** Opens an app and looks whether it really came up before saying so: Android can refuse without telling. */
    private suspend fun open(c: Context, name: String): Pair<Boolean, String> {
        val app = withContext(Dispatchers.IO) { Apps.find(c, name) } ?: return false to "I can't find an app called $name."
        if (c.getSystemService(KeyguardManager::class.java).isKeyguardLocked) return false to "Your phone is locked. Unlock it, then ask me again."
        val before = ScreenControl.instance?.currentPackage()
        val r = withContext(Dispatchers.Main) { Apps.open(c, app.label) }
        if (!r.startsWith("Opened")) return false to r
        val screen = ScreenControl.instance ?: return true to "Opening ${app.label}."   // can't look without screen control
        if (app.pkg != c.packageName) {
            var up = false
            for (i in 0 until 24) { delay(250); if (screen.currentPackage() == app.pkg) { up = true; break } }
            // the same screen as before: Android didn't open it. Another one: a start-up or sign-in page can belong to something else.
            if (!up && screen.currentPackage().let { it == before || it == c.packageName }) return false to "I tried to open ${app.label}, but it didn't come up."
            if (!up) return true to "I've asked Android to open ${app.label}, but I can't see it on the screen yet."
        }
        SpartanApp.instance.sounds.play(Sfx.DONE, 0.55f)
        return true to "${app.label} is open."
    }

    // ---------------------------------------------------------------- hearing without the internet

    /** Is this something that can be done, or an answer that's being waited for? */
    suspend fun understands(c: Context, text: String): Boolean = withContext(Dispatchers.Default) { text.isNotBlank() && (answeredBy(text) || isCommand(c, text)) }

    private fun isCommand(c: Context, text: String) = Learned.all(c).value.any { it.phrase == LearnRules.key(text) } ||
        Reflex.parse(text, LocalDateTime.now()) { Apps.all(c).map { it.label } }.let { it is Reflex.Do || it is Reflex.Ask }

    /**
     * What was said, as far as it can be made out without the internet. [rough] is what free listening wrote down.
     * The recording is listened to again expecting only [Spoken] commands (or an answer, when one is awaited).
     * Null when it wasn't clearly one of them.
     */
    suspend fun hear(c: Context, pcm: ShortArray, rate: Int, rough: String): String? = withContext(Dispatchers.Default) {
        if (understands(c, rough)) return@withContext rough
        if (waiting() != null) listenFor(c, pcm, rate, Spoken.ANSWERS)?.takeIf { Reflex.yesNo(it) != null }?.let { return@withContext it }
        val phrases = Spoken.phrases(Apps.all(c).map { it.label }, Learned.all(c).value.map { it.phrase })
        listenFor(c, pcm, rate, phrases.keys + Spoken.OTHERS)?.let { Spoken.command(it, phrases) }?.let { return@withContext it }
        Spoken.mend(rough).takeIf { it != rough && isCommand(c, it) }
            // said in other words
            ?: rough.takeIf { Brain.understand(c, it) != null }
    }

    private fun listenFor(c: Context, pcm: ShortArray, rate: Int, expect: Collection<String>): String? {
        val model = runCatching { WakeWord.loadModel(c) }.getOrNull() ?: return null
        return runCatching {
            Recognizer(model, rate.toFloat(), JSONArray(expect).toString()).use { rec ->
                val sb = StringBuilder()
                val step = rate / 5
                var i = 0
                while (i < pcm.size) {
                    val part = pcm.copyOfRange(i, minOf(i + step, pcm.size))
                    if (rec.acceptWaveForm(part, part.size)) sb.append(JSONObject(rec.result).optString("text")).append(' ')
                    i += step
                }
                sb.append(JSONObject(rec.finalResult).optString("text"))
                sb.toString().replace(Regex("\\s+"), " ").trim()
            }
        }.getOrNull()
    }
}
