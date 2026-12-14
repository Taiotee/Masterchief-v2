package com.masterchief.v2.assist

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import com.masterchief.v2.MainActivity

/**
 * Lets the user pick Spartan OS as the phone's default digital assistant (Settings → Apps → Default apps →
 * Digital assistant app). Then long-pressing home / the power button opens Cortana listening.
 */
class SpartanAssistService : VoiceInteractionService()

class SpartanSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = SpartanSession(this)
}

class SpartanSession(c: Context) : VoiceInteractionSession(c) {
    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        runCatching {
            startAssistantActivity(
                Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(MainActivity.EXTRA_OPEN, MainActivity.OPEN_CORTANA)
                    .putExtra(MainActivity.EXTRA_LISTEN, true)
            )
        }
        finish()
    }
}

/** Android requires an assistant to name a recognition service; Spartan OS listens with the phone's own recogniser. */
class SpartanRecognitionService : RecognitionService() {
    override fun onStartListening(intent: Intent?, listener: Callback) { runCatching { listener.error(SpeechRecognizer.ERROR_RECOGNIZER_BUSY) } }
    override fun onCancel(listener: Callback) {}
    override fun onStopListening(listener: Callback) {}
}
