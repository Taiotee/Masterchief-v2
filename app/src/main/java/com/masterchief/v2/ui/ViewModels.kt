package com.masterchief.v2.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import android.net.Uri
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.ai.ImageGen
import com.masterchief.v2.data.PortraitOwner
import com.masterchief.v2.data.PortraitStore
import com.masterchief.v2.ai.ChatMessage
import com.masterchief.v2.ai.ModelChoice
import com.masterchief.v2.ai.ModelInfo
import com.masterchief.v2.ai.Personas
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

enum class Persona { CORTANA, CHIEF }

data class ChatUi(
    val messages: List<ChatMessage> = emptyList(),
    val busy: Boolean = false,
    val holo: HoloState = HoloState.IDLE,
)

class ChatViewModel : ViewModel() {
    private val app = SpartanApp.instance

    private val _cortana = MutableStateFlow(ChatUi())
    private val _chief = MutableStateFlow(ChatUi())
    val cortana: StateFlow<ChatUi> = _cortana.asStateFlow()
    val chief: StateFlow<ChatUi> = _chief.asStateFlow()

    fun state(p: Persona) = if (p == Persona.CORTANA) cortana else chief
    private fun flow(p: Persona) = if (p == Persona.CORTANA) _cortana else _chief

    fun send(persona: Persona, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val f = flow(persona)
        if (f.value.busy) return
        f.update { it.copy(messages = it.messages + ChatMessage(true, clean), busy = true, holo = HoloState.THINKING) }
        app.sounds.play(Sfx.SEND)
        viewModelScope.launch {
            val history = f.value.messages.filter { it.meta != ERROR }.takeLast(24)
            try {
                val reply = if (persona == Persona.CORTANA) {
                    app.router.chat(Role.CORTANA, Personas.cortana(), history)
                } else {
                    app.router.chat(Role.CHIEF, Personas.chief(), history)
                }
                val tag = reply.model.label + if (reply.usedBackup) " · backup" else ""
                f.update { it.copy(messages = it.messages + ChatMessage(false, reply.text, tag), busy = false, holo = HoloState.SPEAKING) }
                app.sounds.play(if (persona == Persona.CORTANA) Sfx.REPLY else Sfx.CHIEF)
                kotlinx.coroutines.delay(2200)
                f.update { if (it.holo == HoloState.SPEAKING) it.copy(holo = HoloState.IDLE) else it }
            } catch (e: Exception) {
                f.update {
                    it.copy(
                        messages = it.messages + ChatMessage(false, e.message ?: "Something went wrong", ERROR),
                        busy = false, holo = HoloState.IDLE
                    )
                }
                app.sounds.play(Sfx.ERROR)
            }
        }
    }

    fun clear(persona: Persona) = flow(persona).update { ChatUi() }

    companion object {
        const val ERROR = "error"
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

    fun setSounds(on: Boolean) = viewModelScope.launch { app.settings.setSounds(on) }
    fun setBoot(on: Boolean) = viewModelScope.launch { app.settings.setBootAnimation(on) }
    fun setOverlay(on: Boolean) = viewModelScope.launch { app.settings.setOverlay(on) }
}
