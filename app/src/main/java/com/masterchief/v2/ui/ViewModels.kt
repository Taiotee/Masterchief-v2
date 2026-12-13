package com.masterchief.v2.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import android.net.Uri
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.conversation.ChatUi
import com.masterchief.v2.conversation.Persona
import com.masterchief.v2.data.VoiceSettings
import com.masterchief.v2.voice.VoiceIn
import com.masterchief.v2.voice.WakeWord
import com.masterchief.v2.ai.ImageGen
import com.masterchief.v2.data.PortraitOwner
import com.masterchief.v2.data.PortraitStore
import com.masterchief.v2.ai.ModelChoice
import com.masterchief.v2.ai.ModelInfo
import com.masterchief.v2.ai.Provider
import com.masterchief.v2.ai.Role
import com.masterchief.v2.data.SpartanSettings
import com.masterchief.v2.sound.Sfx
import com.masterchief.v2.ui.components.HoloState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class ChatViewModel : ViewModel() {
    private val app = SpartanApp.instance
    private val conv = app.conversation

    val cortana: StateFlow<ChatUi> = conv.state(Persona.CORTANA)
    val chief: StateFlow<ChatUi> = conv.state(Persona.CHIEF)

    /** Which persona the mic button is listening for, and the live transcript. */
    private val _listening = MutableStateFlow<Persona?>(null)
    val listening: StateFlow<Persona?> = _listening.asStateFlow()
    private val _partial = MutableStateFlow("")
    val partial: StateFlow<String> = _partial.asStateFlow()
    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()
    fun noticeShown() { _notice.value = null }

    /** A voice transcript waiting in the message box for the user to check. */
    private val _draft = MutableStateFlow<Pair<Persona, String>?>(null)
    val draft: StateFlow<Pair<Persona, String>?> = _draft.asStateFlow()
    fun draftTaken() { _draft.value = null }
    private var lastVoiceDraft: String? = null

    fun send(persona: Persona, text: String) {
        // A checked voice command still gets a spoken reply.
        val fromVoice = lastVoiceDraft != null && text.trim() == lastVoiceDraft
        lastVoiceDraft = null
        if (fromVoice) viewModelScope.launch { conv.ask(persona, text, speak = true) } else conv.send(persona, text)
    }
    fun clear(persona: Persona) = conv.clear(persona)
    fun stopSpeaking() = app.voice.stop()

    /** Mic button: listen once, then send what was heard and speak the reply. */
    fun listen(persona: Persona) {
        if (_listening.value != null) return
        viewModelScope.launch {
            _listening.value = persona
            conv.setHolo(persona, HoloState.LISTENING)
            app.sounds.play(Sfx.WAKE)
            val result = WakeWord.pausedWhile {
                kotlinx.coroutines.delay(250)
                VoiceIn.listen(app, onPartial = { _partial.value = it })
            }
            _listening.value = null
            _partial.value = ""
            conv.setHolo(persona, HoloState.IDLE)
            when (result) {
                is VoiceIn.Result.Heard -> {
                    if (app.settings.current().voice.reviewVoice) {
                        lastVoiceDraft = result.text.trim()
                        _draft.value = persona to result.text.trim()
                        app.sounds.play(Sfx.TICK)
                    } else conv.ask(persona, result.text, speak = true)
                }
                VoiceIn.Result.Nothing -> _notice.value = "Didn't catch that"
                is VoiceIn.Result.Failed -> { _notice.value = result.reason; app.sounds.play(Sfx.ERROR) }
            }
        }
    }
}

data class ModelListUi(
    val loading: Boolean = false,
    val models: List<ModelInfo> = emptyList(),
    val error: String? = null,
)

class SettingsViewModel : ViewModel() {
    private val app = SpartanApp.instance

    val settings: StateFlow<SpartanSettings> =
        app.settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, SpartanSettings())

    private val _models = MutableStateFlow(Provider.entries.associateWith { ModelListUi() })
    val models: StateFlow<Map<Provider, ModelListUi>> = _models.asStateFlow()

    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast.asStateFlow()
    fun toastShown() { _toast.value = null }

    fun saveKey(provider: Provider, key: String) = viewModelScope.launch {
        if (provider == Provider.LOCAL) app.settings.setLocalServerUrl(key) else app.settings.setApiKey(provider, key)
        app.sounds.play(Sfx.TICK)
        _toast.value = "${provider.label} saved"
        if (key.isNotBlank()) fetchModels(provider)
    }

    fun fetchModels(provider: Provider) {
        _models.update { it + (provider to it.getValue(provider).copy(loading = true, error = null)) }
        viewModelScope.launch {
            try {
                val list = app.router.listModels(provider)
                _models.update { it + (provider to ModelListUi(models = list)) }
                app.sounds.play(Sfx.REPLY, 0.4f)
            } catch (e: Exception) {
                _models.update { it + (provider to ModelListUi(error = e.message ?: "Failed")) }
                app.sounds.play(Sfx.ERROR)
            }
        }
    }

    fun choose(role: Role, choice: ModelChoice?) = viewModelScope.launch {
        app.settings.setChoice(role, choice)
        app.sounds.play(Sfx.TICK)
    }

    // ---- Portrait Studio ----
    private val _portraitBusy = MutableStateFlow<Map<PortraitOwner, String?>>(emptyMap())
    /** Per portrait: null = idle, otherwise a status line ("Generating…" or an error starting with ⚠). */
    val portraitStatus: StateFlow<Map<PortraitOwner, String?>> = _portraitBusy.asStateFlow()

    private fun status(owner: PortraitOwner, text: String?) = _portraitBusy.update { it + (owner to text) }

    fun generatePortrait(owner: PortraitOwner, prompt: String, provider: Provider, model: String) {
        status(owner, "Generating… this can take up to a minute")
        viewModelScope.launch {
            try {
                val bytes = ImageGen.generate(settings.value, provider, model.trim(), prompt.trim())
                PortraitStore.saveBytes(app, owner, bytes)
                status(owner, null)
                app.sounds.play(Sfx.REPLY)
            } catch (e: Exception) {
                status(owner, "⚠ ${e.message ?: "Generation failed"}")
                app.sounds.play(Sfx.ERROR)
            }
        }
    }

    fun portraitFromGallery(owner: PortraitOwner, uri: Uri) {
        status(owner, "Importing…")
        viewModelScope.launch {
            try {
                PortraitStore.saveFromUri(app, owner, uri)
                status(owner, null)
                app.sounds.play(Sfx.TICK)
            } catch (e: Exception) {
                status(owner, "⚠ ${e.message ?: "Could not use that image"}")
            }
        }
    }

    /** Gallery image waiting to be framed on the crop screen. */
    private val _cropping = MutableStateFlow<Pair<PortraitOwner, android.graphics.Bitmap>?>(null)
    val cropping: StateFlow<Pair<PortraitOwner, android.graphics.Bitmap>?> = _cropping.asStateFlow()

    fun startCrop(owner: PortraitOwner, uri: Uri) {
        status(owner, "Opening image…")
        viewModelScope.launch {
            try {
                _cropping.value = owner to PortraitStore.decode(app, uri)
                status(owner, null)
            } catch (e: Exception) {
                status(owner, "⚠ ${e.message ?: "Could not open that image"}")
            }
        }
    }

    fun cancelCrop() { _cropping.value = null }

    fun saveCrop(left: Int, top: Int, size: Int) {
        val (owner, bitmap) = _cropping.value ?: return
        _cropping.value = null
        viewModelScope.launch {
            try {
                PortraitStore.saveCropped(app, owner, bitmap, left, top, size)
                app.sounds.play(Sfx.REPLY, 0.5f)
            } catch (e: Exception) {
                status(owner, "⚠ ${e.message ?: "Could not save"}")
            }
        }
    }

    fun resetPortrait(owner: PortraitOwner) {
        PortraitStore.reset(app, owner)
        status(owner, null)
        app.sounds.play(Sfx.TICK)
    }

    // ---- Voice ----
    val wakeModel = WakeWord.state

    private val _voices = MutableStateFlow<List<Pair<String, String>>>(emptyList())
    /** Installed English TTS voices as (name, readable label). */
    val voices: StateFlow<List<Pair<String, String>>> = _voices.asStateFlow()

    fun loadVoices() = viewModelScope.launch {
        WakeWord.refresh(app)
        _voices.value = app.voice.voices().map { v ->
            val region = v.locale.displayCountry.ifBlank { v.locale.country }
            val kind = if (v.isNetworkConnectionRequired) "online" else "offline"
            v.name to "${v.name.substringAfter("-x-").substringBefore("-").uppercase()} · $region · $kind"
        }
    }

    fun updateVoice(v: VoiceSettings) = viewModelScope.launch { app.settings.setVoice(v) }

    fun testVoice(p: Persona) = viewModelScope.launch {
        val line = if (p == Persona.CORTANA) "Cortana online. All systems green, Spartan. What do you need?"
        else "Master Chief reporting. Standing by for orders."
        WakeWord.pausedWhile { app.voice.speak(p, line, settings.value.voice) }
    }

    fun downloadWakeModel() = viewModelScope.launch { WakeWord.download(app) }

    fun setSounds(on: Boolean) = viewModelScope.launch { app.settings.setSounds(on) }
    fun setBoot(on: Boolean) = viewModelScope.launch { app.settings.setBootAnimation(on) }
    fun setOverlay(on: Boolean) = viewModelScope.launch { app.settings.setOverlay(on) }
}
