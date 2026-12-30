package com.masterchief.v2.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import androidx.core.content.ContextCompat
import com.masterchief.v2.conversation.Persona
import com.masterchief.v2.data.VoiceSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import org.json.JSONObject
import org.vosk.Recognizer

/**
 * Lets the user talk over Cortana or Chief. While a reply is spoken, the microphone listens
 * (with the phone's echo cancelling) through the offline speech engine. Words that are just her own
 * voice coming back are ignored; when the user really speaks ("wait", "no, I meant…"), she stops.
 */
object BargeIn {

    sealed interface Outcome {
        data object Finished : Outcome
        /** The user cut in; [heard] is what the offline engine caught of it (may be rough). */
        data class Interrupted(val heard: String) : Outcome
    }

    private val CUT_WORDS = setOf(
        "stop", "wait", "no", "nope", "hold", "actually", "cortana", "chief", "sorry", "hang", "enough", "quiet", "pause", "shut", "okay", "ok",
    )

    private fun words(t: String) = Regex("[a-z']+").findAll(t.lowercase()).map { it.value }.filter { it != "unk" }.toList()

    /** Speaks [text]; returns [Outcome.Interrupted] if the user talked over it. */
    suspend fun speak(context: Context, voice: VoiceOut, persona: Persona, text: String, settings: VoiceSettings, sure: Boolean = true): Outcome {
        val canListen = settings.bargeIn &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
            WakeWord.loadModel(context) != null
        if (!canListen) {
            Loud.answering(context, sure) { voice.speak(persona, text, settings) }
            return Outcome.Finished
        }
        val replyWords = words(VoiceOut.cleanForSpeech(text)).toSet()
        val heard = CompletableDeferred<String>()
        return coroutineScope {
            val monitor = launch(Dispatchers.IO) { watch(context, replyWords, heard) }
            val speaking = launch { Loud.answering(context, sure) { voice.speak(persona, text, settings) } }
            select<Unit> {
                speaking.onJoin { }
                heard.onAwait { }
            }
            if (heard.isCompleted) {
                voice.stop()
                speaking.join()
                monitor.cancel()
                Outcome.Interrupted(heard.await())
            } else {
                monitor.cancel()
                Outcome.Finished
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun watch(context: Context, replyWords: Set<String>, heard: CompletableDeferred<String>) = coroutineScope {
        val model = WakeWord.loadModel(context) ?: return@coroutineScope
        val rec = Recognizer(model, 16000f)
        val minBuf = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        // VOICE_COMMUNICATION turns on the phone's echo cancelling, so her own voice is mostly removed
        val ar = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, 8192))
        val aec = if (AcousticEchoCanceler.isAvailable()) runCatching { AcousticEchoCanceler.create(ar.audioSessionId)?.apply { enabled = true } }.getOrNull() else null
        val ns = if (NoiseSuppressor.isAvailable()) runCatching { NoiseSuppressor.create(ar.audioSessionId)?.apply { enabled = true } }.getOrNull() else null
        try {
            if (ar.state != AudioRecord.STATE_INITIALIZED) return@coroutineScope
            MicRoute.attach(context, ar)
            ar.startRecording()
            MicRoute.started(ar)
            val start = System.currentTimeMillis()
            val buf = ShortArray(1600)
            while (isActive && !heard.isCompleted) {
                val n = ar.read(buf, 0, buf.size)
                if (n <= 0) continue
                if (System.currentTimeMillis() - start < 700) continue   // let her start speaking first
                val final = rec.acceptWaveForm(buf, n)
                val text = runCatching {
                    if (final) JSONObject(rec.result).optString("text") else JSONObject(rec.partialResult).optString("partial")
                }.getOrDefault("")
                val fresh = words(text).filter { it !in replyWords }
                if (fresh.any { it in CUT_WORDS } || fresh.size >= 2) {
                    heard.complete(text)
                    break
                }
            }
        } catch (_: Exception) {
        } finally {
            runCatching { ar.stop() }
            ar.release()
            runCatching { aec?.release() }
            runCatching { ns?.release() }
            rec.close()
        }
    }

    /** Phrases that mean "we're done" in a voice session. */
    private val END = Regex("^(that'?s (all|it|enough)|thanks?( you)?( cortana| chief)?|thank you( so much)?|goodbye|bye( bye)?|never ?mind|nothing|no thanks?|i'?m (good|done|fine)|stop|cancel|go to sleep|dismissed)[.! ]*$")

    fun isGoodbye(text: String) = END.matches(text.trim().lowercase())

    /** "stop" / "wait" / "shush" alone: just stop talking and listen. */
    fun isJustStop(text: String) = Regex("^(stop|wait|hold on|hang on|shh+|quiet|be quiet|ok(ay)?|enough|pause)[.! ]*$").matches(text.trim().lowercase())
}
