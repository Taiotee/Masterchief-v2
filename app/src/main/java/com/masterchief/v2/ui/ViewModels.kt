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

    /** [byUser]: typed (or checked and sent) by the user in the chat, rather than prepared by the app or another app. */
    fun send(persona: Persona, text: String, byUser: Boolean = false) {
        // A checked voice command still gets a spoken reply.
        val fromVoice = lastVoiceDraft != null && text.trim() == lastVoiceDraft
        lastVoiceDraft = null
        if (fromVoice) viewModelScope.launch { conv.ask(persona, text, speak = true, byUser = byUser) } else conv.send(persona, text, byUser)
    }
    fun clear(persona: Persona) = conv.clear(persona)

    /** The current voice conversation, and whether she is speaking in it right now. */
    private var session: kotlinx.coroutines.Job? = null
    @Volatile private var speakingNow = false
    @Volatile private var tappedToInterrupt = false
    @Volatile private var liveNow = false

    /**
     * Mic button: a voice conversation. Listens, sends what was heard, speaks the reply (talk over her —
     * or tap the mic — to interrupt), then keeps listening for a follow-up until you go quiet.
     */
    fun listen(persona: Persona) {
        if (session?.isActive == true) {
            // tapping the mic while she talks interrupts her and listens again
            if (liveNow) { if (speakingNow) com.masterchief.v2.voice.LiveTalk.hush() else com.masterchief.v2.voice.LiveTalk.end(); return }
            if (speakingNow) { tappedToInterrupt = true; com.masterchief.v2.voice.LiveEar.interrupt(); app.voice.stop() }
            return
        }
        session = viewModelScope.launch(com.masterchief.v2.update.CrashWatch.guard {
            _listening.value = null; _partial.value = ""; speakingNow = false; liveNow = false
            conv.setHolo(persona, HoloState.IDLE)
            _notice.value = "Something went wrong, so the conversation ended. Tap Mic to start again."
        }) {
            WakeWord.pausedWhile {
                // Live conversation (Gemini Live): one continuous two-way voice stream, like a phone call.
                val vs0 = app.settings.current().voice
                // earbuds' mic first (if chosen), so the chime means it's ready
                try {
                if (vs0.mic != com.masterchief.v2.voice.MicRoute.PHONE) { _listening.value = persona; _partial.value = "Connecting the Bluetooth mic…" }
                com.masterchief.v2.voice.MicRoute.start(app, vs0.mic, keep = true) { _notice.value = it }?.let { _notice.value = it }
                _partial.value = ""
                _listening.value = null
                if (com.masterchief.v2.voice.LiveTalk.usable(app, vs0)) {
                    if (com.masterchief.v2.voice.MicRoute.chimeNow()) app.sounds.play(Sfx.WAKE)
                    _listening.value = persona
                    conv.setHolo(persona, HoloState.LISTENING)
                    liveNow = true
                    val ran = try {
                        com.masterchief.v2.voice.LiveTalk.converse(app, persona, vs0, object : com.masterchief.v2.voice.LiveTalk.Ui {
                            override fun phase(p: com.masterchief.v2.voice.LiveTalk.Phase) {
                                speakingNow = p == com.masterchief.v2.voice.LiveTalk.Phase.SPEAKING
                                _listening.value = if (p == com.masterchief.v2.voice.LiveTalk.Phase.LISTENING) persona else null
                                conv.setHolo(persona, when (p) {
                                    com.masterchief.v2.voice.LiveTalk.Phase.LISTENING -> HoloState.LISTENING
                                    com.masterchief.v2.voice.LiveTalk.Phase.THINKING -> HoloState.THINKING
                                    com.masterchief.v2.voice.LiveTalk.Phase.SPEAKING -> HoloState.SPEAKING
                                })
                                if (p != com.masterchief.v2.voice.LiveTalk.Phase.LISTENING) _partial.value = ""
                            }
                            override fun user(text: String) { _partial.value = text }
                            override fun status(text: String) { _partial.value = text }
                        })
                    } finally {
                        liveNow = false
                        speakingNow = false
                    }
                    _listening.value = null
                    _partial.value = ""
                    conv.setHolo(persona, HoloState.IDLE)
                    if (ran) { app.sounds.play(Sfx.SESSION_END, 0.5f); return@pausedWhile }
                    if (!vs0.liveFallback) {
                        // the user chose Gemini Live: say why it didn't start rather than switching engines behind their back
                        _notice.value = (if (com.masterchief.v2.voice.LiveTalk.dropped) "Gemini Live stopped: " else "Gemini Live couldn't start: ") + "${com.masterchief.v2.voice.LiveTalk.lastError}. " +
                            "Try again, or choose the standard engine in Systems → Voice & sound → Voice."
                        app.sounds.play(Sfx.ERROR)
                        return@pausedWhile
                    }
                    val say = com.masterchief.v2.voice.LiveTalk.handover()
                    _notice.value = "$say (${com.masterchief.v2.voice.LiveTalk.lastError.take(160)})"
                    com.masterchief.v2.voice.Loud.answering(app) { app.voice.speak(persona, say, vs0) }
                } else if (vs0.liveVoice && !vs0.liveFallback && !com.masterchief.v2.local.Offline.noInternet(app)) {
                    _notice.value = "Gemini Live can't start: ${com.masterchief.v2.voice.LiveTalk.whyNot(app)}. Or choose the standard engine in Systems → Voice & sound → Voice."
                    app.sounds.play(Sfx.ERROR)
                    return@pausedWhile
                }
                if (com.masterchief.v2.local.Offline.noInternet(app)) _notice.value = "No internet, so only simple commands work. Ask “what can you do offline?”"
                var turn = 0
                var followUntil = 0L
                // Natural conversation: one open mic, so nothing said while/after she speaks is lost.
                val live = com.masterchief.v2.voice.LiveEar.usable(app, app.settings.current().voice)
                var next: VoiceIn.Result? = null
                var lastReply = ""
                while (true) {
                    _listening.value = persona
                    conv.setHolo(persona, HoloState.LISTENING)
                    val result = next ?: run {
                        if (turn == 0 && com.masterchief.v2.voice.MicRoute.chimeNow()) app.sounds.play(Sfx.WAKE)
                        if (live) {
                            com.masterchief.v2.voice.LiveEar.listen(
                                app,
                                waitMs = if (turn == 0) 8000L else maxOf(3000L, followUntil - System.currentTimeMillis()),
                                ignoreMs = if (turn == 0) 350L else 0L,
                                lastReply = lastReply,
                                onPartial = { _partial.value = it },
                            )
                        } else {
                            kotlinx.coroutines.delay(250)
                            VoiceIn.listen(app, onPartial = { _partial.value = it }).let { if (it is VoiceIn.Result.Heard && com.masterchief.v2.voice.VoiceId.check(app) != null) it.copy(sure = false) else it }
                        }
                    }
                    next = null
                    _listening.value = null
                    _partial.value = ""
                    conv.setHolo(persona, HoloState.IDLE)
                    when (result) {
                        is VoiceIn.Result.Heard -> {
                            if (turn > 0 && com.masterchief.v2.voice.BargeIn.isGoodbye(result.text) && !com.masterchief.v2.messages.MessageGate.answeredBy(result.text) && !com.masterchief.v2.local.Offline.answeredBy(result.text)) { app.sounds.play(Sfx.SESSION_END, 0.6f); break }
                            // the live transcript was shown while speaking; send straight away
                            val reply = conv.ask(persona, result.text, speak = false, byUser = true, sure = result.sure)
                            if (reply.isBlank()) break
                            val vs = app.settings.current().voice
                            // a message was read out: always wait for the answer
                            val follow = com.masterchief.v2.local.Offline.followUp(reply, com.masterchief.v2.messages.MessageGate.followUp(reply, vs.followUpSeconds))
                            conv.setHolo(persona, HoloState.SPEAKING)
                            tappedToInterrupt = false
                            speakingNow = true
                            val aloud = com.masterchief.v2.voice.Loud.spoken(app, result.text, reply)
                            if (live) {
                                val (heard, interrupted) = try {
                                    com.masterchief.v2.voice.LiveEar.speakThenListen(
                                        app, app.voice, persona, aloud, vs,
                                        waitMs = if (follow <= 0) 0L else follow * 1000L,
                                        onListening = {
                                            speakingNow = false
                                            _listening.value = persona
                                            conv.setHolo(persona, HoloState.LISTENING)
                                        },
                                        onPartial = { _partial.value = it },
                                    )
                                } finally {
                                    speakingNow = false
                                }
                                turn++
                                lastReply = reply
                                when {
                                    // "stop" / "wait" on its own: she has stopped; listen for what comes next
                                    heard is VoiceIn.Result.Heard && interrupted && com.masterchief.v2.voice.BargeIn.isJustStop(heard.text) -> {
                                        followUntil = System.currentTimeMillis() + 10_000L
                                        continue
                                    }
                                    heard is VoiceIn.Result.Heard -> { next = heard; continue }
                                    interrupted -> { followUntil = System.currentTimeMillis() + 10_000L; continue }
                                    else -> {
                                        _listening.value = null
                                        _partial.value = ""
                                        conv.setHolo(persona, HoloState.IDLE)
                                        if (follow > 0) app.sounds.play(Sfx.SESSION_END, 0.5f)
                                        break
                                    }
                                }
                            }
                            val out = try {
                                com.masterchief.v2.voice.BargeIn.speak(app, app.voice, persona, aloud, vs)
                            } finally {
                                speakingNow = false
                            }
                            conv.setHolo(persona, HoloState.IDLE)
                            turn++
                            if (out is com.masterchief.v2.voice.BargeIn.Outcome.Interrupted || tappedToInterrupt) {
                                app.sounds.play(Sfx.INTERRUPT)
                                followUntil = System.currentTimeMillis() + 10_000L
                                continue
                            }
                            if (follow <= 0) break
                            followUntil = System.currentTimeMillis() + follow * 1000L
                        }
                        VoiceIn.Result.Nothing -> {
                            if (turn > 0 && System.currentTimeMillis() < followUntil) continue
                            if (turn > 0) app.sounds.play(Sfx.SESSION_END, 0.5f)
                            if (turn == 0) _notice.value = "Didn't catch that"
                            break
                        }
                        is VoiceIn.Result.Failed -> {
                            if (turn == 0) { _notice.value = result.reason; app.sounds.play(Sfx.ERROR) }
                            break
                        }
                    }
                }
                } finally { com.masterchief.v2.voice.MicRoute.stop(app) }
            }
        }
    }

    /** Ends a voice conversation (e.g. the user typed instead). */
    fun endVoice() {
        com.masterchief.v2.voice.LiveTalk.end()
        session?.cancel()
        app.voice.stop()
        _listening.value = null
        _partial.value = ""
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
        val line = if (p == Persona.CORTANA) "Hey, I'm here. Quiet morning so far — nothing urgent came in, and your afternoon is clear. Want me to keep an eye on anything?"
        else "Chief here. Ready when you are. Give me the objective, and I'll take care of it."
        WakeWord.pausedWhile { app.voice.speak(p, line, settings.value.voice) }
    }

    fun downloadWakeModel() = viewModelScope.launch { WakeWord.download(app) }

    fun setSounds(on: Boolean) = viewModelScope.launch { app.settings.setSounds(on) }
    fun setBoot(on: Boolean) = viewModelScope.launch { app.settings.setBootAnimation(on) }
    fun setOverlay(on: Boolean) = viewModelScope.launch { app.settings.setOverlay(on) }
}
