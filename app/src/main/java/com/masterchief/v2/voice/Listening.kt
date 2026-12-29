package com.masterchief.v2.voice

import android.content.Context
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.overlay.FloatingBubbleService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Turning the always-on wake word off, pausing it for a while, or back on — by voice, tool or notification. */
object Listening {

    private const val PREFS = "listening"
    private val _pausedUntil = MutableStateFlow(0L)
    val pausedUntil: StateFlow<Long> = _pausedUntil.asStateFlow()

    fun load(context: Context) {
        _pausedUntil.value = context.getSharedPreferences(PREFS, 0).getLong("paused_until", 0L)
    }

    fun isPaused() = System.currentTimeMillis() < _pausedUntil.value

    fun untilText(): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(_pausedUntil.value))

    private fun setPaused(context: Context, until: Long) {
        _pausedUntil.value = until
        context.getSharedPreferences(PREFS, 0).edit().putLong("paused_until", until).apply()
    }

    /** [minutes] null = switch the wake word off until turned back on. Returns what to say. */
    suspend fun stop(context: Context, minutes: Int?): String {
        val repo = SpartanApp.instance.settings
        return if (minutes == null) {
            setPaused(context, 0)
            repo.setVoice(repo.current().voice.copy(wakeWord = false))
            "Wake word off. I'm not listening any more. Long-press my icon or tap Mic and say “start listening” to turn it back on."
        } else {
            val m = minutes.coerceIn(1, 24 * 60)
            setPaused(context, System.currentTimeMillis() + m * 60_000L)
            FloatingBubbleService.start(context) // the service resumes listening when the time is up
            "Going quiet until ${untilText()}. I'll start listening again by myself."
        }
    }

    suspend fun start(context: Context): String {
        setPaused(context, 0)
        if (WakeWord.state.value != WakeWord.ModelState.Ready) return "The wake word engine isn't installed yet — install it in Systems → Voice & sound → Voice."
        val repo = SpartanApp.instance.settings
        repo.setVoice(repo.current().voice.copy(wakeWord = true))
        FloatingBubbleService.start(context)
        return "Listening again. Say “Cortana” or “Chief” any time."
    }

    sealed interface Command {
        data class Stop(val minutes: Int?) : Command
        data object Start : Command
        data class VoiceMatch(val on: Boolean) : Command
        data object NotMe : Command
    }

    private val notMeRx = Regex("\\b(that|it) (wasn'?t|was not|isn'?t) me\\b|\\bnot (me|my voice)\\b|\\bwrong (person|voice)\\b|\\bthat was (the )?(tv|video|telly|television|someone else)\\b")

    private val matchOffRx = Regex(
        "\\b((turn|switch) off (the )?voice ?(match(ing)?|lock|recognition|id|check)|voice ?(match(ing)?|lock|recognition) off|" +
            "disable (the )?voice ?(match(ing)?|lock)|answer (anyone|any voice|everyone|everybody)|listen to (anyone|everyone|any voice))\\b"
    )
    private val matchOnRx = Regex(
        "\\b((turn|switch) on (the )?voice ?(match(ing)?|lock|recognition|id|check)|voice ?(match(ing)?|lock|recognition) on|" +
            "enable (the )?voice ?(match(ing)?|lock)|(only )?(answer|listen to|respond to) only my voice|only (answer|listen to|respond to) me|only my voice)\\b"
    )

    /** Turns "answer only my voice" on or off. */
    suspend fun setVoiceMatch(context: Context, on: Boolean): String {
        val repo = SpartanApp.instance.settings
        val sec = repo.current().security
        if (on) {
            VoicePrint.refresh(context)
            VoiceId.refresh(context)
            if (VoicePrint.print.value == null && VoiceId.print.value == null)
                return "I don't have your voiceprint yet — record it in Systems → Security & privacy (Record my voice), then I can match it."
        }
        repo.setSecurity(sec.copy(voiceLock = on && VoicePrint.print.value != null, voiceTalk = on))
        return if (on) "Voice matching on — I'll only answer your voice." else "Voice matching off — I'll answer anyone who says my name."
    }

    private val stopRx = Regex(
        "\\b(stop listening|stop the wake ?word|go quiet|be quiet|go to sleep|mute (yourself|the mic(rophone)?|listening)|" +
            "turn off (the )?(wake ?word|listening|mic(rophone)?)|pause (listening|the wake ?word)|don'?t listen|stop eavesdropping)\\b"
    )
    private val startRx = Regex(
        "\\b(start listening|resume listening|listen again|wake up|turn on (the )?(wake ?word|listening)|unmute|you can listen)\\b"
    )
    private val forRx = Regex("\\b(for|in)\\s+(an?|one|two|three|four|five|ten|fifteen|twenty|thirty|forty[- ]five|\\d+)\\s*(minutes?|mins?|hours?|hrs?)\\b")

    private fun number(s: String) = when (s) {
        "a", "an", "one" -> 1; "two" -> 2; "three" -> 3; "four" -> 4; "five" -> 5; "ten" -> 10
        "fifteen" -> 15; "twenty" -> 20; "thirty" -> 30; "forty-five", "forty five" -> 45
        else -> s.toIntOrNull() ?: 1
    }

    /** Recognises a listening command in what the user said (handled instantly, no AI needed). */
    fun parse(text: String): Command? {
        val t = text.lowercase()
        if (notMeRx.containsMatchIn(t)) return Command.NotMe
        if (matchOffRx.containsMatchIn(t)) return Command.VoiceMatch(false)
        if (matchOnRx.containsMatchIn(t)) return Command.VoiceMatch(true)
        if (startRx.containsMatchIn(t)) return Command.Start
        if (!stopRx.containsMatchIn(t)) return null
        val m = forRx.find(t) ?: return Command.Stop(null)
        val n = number(m.groupValues[2])
        return Command.Stop(if (m.groupValues[3].startsWith("h")) n * 60 else n)
    }
}
