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
        com.masterchief.v2.update.CrashWatch.install(this)
        com.masterchief.v2.phone.NotificationStore.load(this)
        com.masterchief.v2.voice.Listening.load(this)
        runCatching { com.masterchief.v2.docs.IndexWorker.schedule(this) }
        // since v2 of the search it also reads WhatsApp's received documents and the memory card: go through them once, soon
        runCatching {
            val p = getSharedPreferences("doc_index", 0)
            if (p.getInt("reach", 1) < 2) { p.edit().putInt("reach", 2).apply(); com.masterchief.v2.docs.IndexWorker.kick(this, 0) }
        }
        runCatching { com.masterchief.v2.auto.CleanupWorker.schedule(this) }
        runCatching { com.masterchief.v2.auto.CleanupWorker.catchUp(this) }
        runCatching { com.masterchief.v2.auto.NotificationTidy.ensureListener(this) }
        runCatching { com.masterchief.v2.finance.FinanceWorker.schedule(this) }
        runCatching { com.masterchief.v2.voice.Loud.settle(this) }
        runCatching { com.masterchief.v2.auto.Reminders.rescheduleAll(this) }
        runCatching { com.masterchief.v2.auto.Routines.schedule(this) }
        runCatching { com.masterchief.v2.auto.Proactive.schedule(this) }
        runCatching { com.masterchief.v2.drive.Parking.arm(this) }
        runCatching { com.masterchief.v2.update.Updater.schedule(this) }
        runCatching { com.masterchief.v2.skills.Skills.schedule(this) }
        runCatching { com.masterchief.v2.update.CrashWatch.checkOnStart(this) }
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
            tools = { PhoneTools.specs to withDoneTone(PhoneTools.executor(this)) },
        )
        com.masterchief.v2.actions.Approvals.onFinished = { a ->
            conversation.sentFromCard(a.id, a.state == com.masterchief.v2.actions.Approvals.State.DONE, a.result ?: "")
        }
    }

    /** Tools that change something: a short "done" tone when one succeeds. */
    private val ACTION_TOOLS = setOf(
        "set_reminder", "cancel_reminder", "mark_reminder_urgent", "set_alarm", "run_routine", "set_brightness", "do_not_disturb", "clear_notifications",
        "mute_notifications", "notification_vip", "open_app", "open_file", "open_app_info", "remember", "forget", "set_listening", "set_voice_match",
        "tap", "type_text", "press", "show_photos",
    )

    private fun withDoneTone(base: com.masterchief.v2.ai.ToolExecutor): com.masterchief.v2.ai.ToolExecutor = { name, args ->
        val r = base(name, args)
        val failed = Regex("^(NO ACCESS|WAITING FOR|A message is waiting|NOT DRAFTED|NO EMAIL|STOPPED|USER DID NOT|Couldn't|Could not|No |None |Unknown|File not found|That time|Give the time|Failed|⚠)", RegexOption.IGNORE_CASE)
            .containsMatchIn(r.trimStart())
        when {
            name == "delete_duplicates" && r.startsWith("Removed") -> Unit   // the clean-up plays its own sweep
            name in ACTION_TOOLS && !failed -> sounds.play(com.masterchief.v2.sound.Sfx.DONE, 0.55f)
        }
        r
    }

    companion object {
        lateinit var instance: SpartanApp
            private set
    }
}
