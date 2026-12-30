package com.masterchief.v2.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/** One-shot speech-to-text using the phone's speech recogniser (Google). */
object VoiceIn {

    sealed interface Result {
        /** [sure]: false when the voice was checked and it wasn't certain that it was the user. */
        data class Heard(val text: String, val sure: Boolean = true) : Result
        data object Nothing : Result
        data class Failed(val reason: String) : Result
    }

    fun available(context: Context) = SpeechRecognizer.isRecognitionAvailable(context)

    /**
     * Listens for one utterance. [onPartial] receives live text, [onLevel] the input
     * level 0..1 for animations. Must be called with RECORD_AUDIO granted.
     */
    /**
     * The phone's real speech recogniser. When Spartan OS is the default assistant, Android would otherwise route
     * recognition to Spartan's own placeholder service, so pick another one explicitly (Google's first).
     */
    private fun isDefaultAssistant(context: Context): Boolean = runCatching {
        context.getSystemService(android.app.role.RoleManager::class.java).isRoleHeld(android.app.role.RoleManager.ROLE_ASSISTANT)
    }.getOrDefault(false)

    private fun recognizerComponent(context: Context): android.content.ComponentName? = runCatching {
        context.packageManager.queryIntentServices(android.content.Intent("android.speech.RecognitionService"), 0)
            .map { it.serviceInfo }
            .filter { it.packageName != context.packageName }
            .sortedByDescending { it.packageName == "com.google.android.googlequicksearchbox" || it.packageName == "com.google.android.tts" }
            .firstOrNull()?.let { android.content.ComponentName(it.packageName, it.name) }
    }.getOrNull()

    /**
     * Android 13+: gives the phone's recogniser a recording made by Spartan (so nothing said before it was ready
     * is lost). Recognisers that don't support this hear nothing and report Nothing.
     */
    @androidx.annotation.RequiresApi(33)
    suspend fun fromAudio(context: Context, pcm: ShortArray, rate: Int, offline: Boolean = false): Result = withContext<Result>(Dispatchers.Main) {
        if (!available(context)) return@withContext Result.Failed("no recogniser")
        suspendCancellableCoroutine<Result> { cont ->
            val pipe = android.os.ParcelFileDescriptor.createPipe()
            val recognizer = (if (offline && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) SpeechRecognizer.createOnDeviceSpeechRecognizer(context) else null)
                ?: (if (isDefaultAssistant(context)) recognizerComponent(context) else null)?.let { SpeechRecognizer.createSpeechRecognizer(context, it) }
                ?: SpeechRecognizer.createSpeechRecognizer(context)
            fun finish(r: Result) {
                if (cont.isActive) cont.resume(r)
                runCatching { recognizer.destroy() }
                runCatching { pipe[0].close() }
            }
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onError(error: Int) { finish(if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) Result.Nothing else Result.Failed("error $error")) }
                override fun onResults(results: Bundle?) {
                    val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                    finish(if (text.isBlank()) Result.Nothing else Result.Heard(text))
                }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, offline)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0])
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, android.media.AudioFormat.ENCODING_PCM_16BIT)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, rate)
            recognizer.startListening(intent)
            Thread {
                runCatching {
                    android.os.ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { out ->
                        val bytes = ByteArray((pcm.size + rate) * 2)   // the recording, then a second of silence to end it
                        for (i in pcm.indices) { bytes[2 * i] = (pcm[i].toInt() and 255).toByte(); bytes[2 * i + 1] = (pcm[i].toInt() shr 8 and 255).toByte() }
                        out.write(bytes)
                    }
                }
            }.start()
            cont.invokeOnCancellation {
                runCatching { recognizer.cancel(); recognizer.destroy() }
                runCatching { pipe[0].close() }
            }
        }
    }

    suspend fun listen(
        context: Context,
        onPartial: (String) -> Unit = {},
        onLevel: (Float) -> Unit = {},
    ): Result = withContext<Result>(Dispatchers.Main) {
        if (!available(context)) return@withContext Result.Failed("Speech recognition isn't available. Install or update the Google app.")
        MicRoute.dropLead()
        suspendCancellableCoroutine<Result> { cont ->
            // The phone's normal recogniser, as before — unless Spartan OS is the default assistant, when Android would
            // send recognition to Spartan's own placeholder service; then name a real one explicitly.
            val recognizer = (if (isDefaultAssistant(context)) recognizerComponent(context) else null)
                ?.let { SpeechRecognizer.createSpeechRecognizer(context, it) }
                ?: SpeechRecognizer.createSpeechRecognizer(context)
            fun finish(r: Result) {
                if (cont.isActive) cont.resume(r)
                runCatching { recognizer.destroy() }
            }
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) { onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f)) }
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onError(error: Int) {
                    finish(
                        when (error) {
                            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> Result.Nothing
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> Result.Failed("Microphone permission is needed")
                            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> Result.Failed("No connection for speech recognition")
                            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> Result.Failed("Speech recogniser is busy, try again")
                            else -> Result.Failed("Didn't catch that (error $error)")
                        }
                    )
                }
                override fun onResults(results: Bundle?) {
                    val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                    finish(if (text.isBlank()) Result.Nothing else Result.Heard(text))
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let(onPartial)
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, com.masterchief.v2.local.Offline.noInternet(context))
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
            recognizer.startListening(intent)
            MicRoute.byService()
            cont.invokeOnCancellation {
                runCatching { recognizer.cancel(); recognizer.destroy() }
            }
        }
    }
}
