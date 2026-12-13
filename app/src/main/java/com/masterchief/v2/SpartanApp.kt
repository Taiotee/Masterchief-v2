package com.masterchief.v2

import android.app.Application
import com.masterchief.v2.ai.AiRouter
import com.masterchief.v2.data.SecureStore
import com.masterchief.v2.data.SettingsRepository
import com.masterchief.v2.ai.PhoneTools
import com.masterchief.v2.conversation.Conversation
import com.masterchief.v2.sound.SoundFx
import com.masterchief.v2.voice.VoiceOut
import com.masterchief.v2.voice.WakeWord

/** Application entry point; owns the single instances every screen and service share. */
class SpartanApp : Application() {

    lateinit var settings: SettingsRepository
        private set
    lateinit var router: AiRouter
        private set
    lateinit var sounds: SoundFx
        private set
    lateinit var voice: VoiceOut
        private set
    lateinit var conversation: Conversation
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        com.masterchief.v2.phone.NotificationStore.load(this)
        com.masterchief.v2.voice.Listening.load(this)
        runCatching { com.masterchief.v2.docs.IndexWorker.schedule(this) }
        runCatching { com.masterchief.v2.auto.CleanupWorker.schedule(this) }
        runCatching { com.masterchief.v2.auto.Reminders.rescheduleAll(this) }
        runCatching { com.masterchief.v2.auto.Routines.schedule(this) }
        runCatching { com.masterchief.v2.auto.Proactive.schedule(this) }
        settings = SettingsRepository(this, SecureStore())
        router = AiRouter(settings)
        sounds = SoundFx(this, settings)
        voice = VoiceOut(this)
        conversation = Conversation(
            appContext = this,
            router = router,
            sounds = sounds,
            speaker = { p, text -> WakeWord.pausedWhile { voice.speak(p, text, settings.current().voice) } },
            speakReplies = { settings.current().voice.speakReplies },
            tools = { PhoneTools.specs to PhoneTools.executor(this) },
        )
        com.masterchief.v2.actions.Approvals.onFinished = { a ->
            conversation.note(
                com.masterchief.v2.conversation.Persona.CORTANA,
                (if (a.state == com.masterchief.v2.actions.Approvals.State.DONE) "✓ " else "⚠ ") + (a.result ?: "")
            )
        }
    }

    companion object {
        lateinit var instance: SpartanApp
            private set
    }
}
