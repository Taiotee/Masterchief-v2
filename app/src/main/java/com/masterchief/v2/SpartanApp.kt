package com.masterchief.v2

import android.app.Application
import com.masterchief.v2.ai.AiRouter
import com.masterchief.v2.data.SecureStore
import com.masterchief.v2.data.SettingsRepository
import com.masterchief.v2.sound.SoundFx

/** Application entry point; owns the single instances every screen and service share. */
class SpartanApp : Application() {

    lateinit var settings: SettingsRepository
        private set
    lateinit var router: AiRouter
        private set
    lateinit var sounds: SoundFx
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        settings = SettingsRepository(this, SecureStore())
        router = AiRouter(settings)
        sounds = SoundFx(this, settings)
    }

    companion object {
        lateinit var instance: SpartanApp
            private set
    }
}
