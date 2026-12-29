package com.masterchief.v2.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.masterchief.v2.ai.ModelChoice
import com.masterchief.v2.ai.Provider
import com.masterchief.v2.ai.Role
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "spartan_settings")

/** Snapshot of everything the user can configure. API keys are already decrypted here. */
data class SpartanSettings(
    val openRouterKey: String = "",
    val geminiKey: String = "",
    val localServerUrl: String = "",
    val choices: Map<Role, ModelChoice> = emptyMap(),
    val soundsOn: Boolean = true,
    val overlayOn: Boolean = false,
    val bootAnimationOn: Boolean = true,
    val voice: VoiceSettings = VoiceSettings(),
    /** Linked mailboxes; the first one is the primary (used for new emails). */
    val mailAccounts: List<com.masterchief.v2.email.MailConfig> = emptyList(),
    val importantEmailAlerts: Boolean = true,
    val security: SecuritySettings = SecuritySettings(),
) {
    fun keyFor(provider: Provider): String = when (provider) {
        Provider.OPENROUTER -> openRouterKey
        Provider.GEMINI -> geminiKey
        Provider.LOCAL -> ""
    }

    fun isConfigured(provider: Provider): Boolean = when (provider) {
        Provider.OPENROUTER -> openRouterKey.isNotBlank()
        Provider.GEMINI -> geminiKey.isNotBlank()
        Provider.LOCAL -> localServerUrl.isNotBlank()
    }
}

/** Voice output/input preferences. Voice names are Android TTS voice names ("" = automatic). */
data class SecuritySettings(
    /** Fingerprint/face/PIN to open Spartan OS. */
    val appLock: Boolean = false,
    /** Fingerprint/face/PIN before anything is sent on the user's behalf. */
    val approveWithBiometric: Boolean = true,
    /** Wake word answers only the enrolled voice. */
    val voiceLock: Boolean = false,
    /** 0 = relaxed … 1 = strict. */
    val voiceStrictness: Float = 0.5f,
    /** After waking, only the user's voice is listened to (once it has been recorded for this). */
    val voiceTalk: Boolean = true,
)

data class VoiceSettings(
    val speakReplies: Boolean = true,
    /** Mic in chat: put the transcript in the message box to check before sending. */
    val reviewVoice: Boolean = true,
    /** Wake word / floating icons: show the transcript with a short tap-to-cancel window. */
    val confirmHandsFree: Boolean = true,
    /** Talk over Cortana/Chief to stop them and say something new. */
    val bargeIn: Boolean = true,
    /** One open mic for the whole conversation, written down by Gemini: no gaps, nothing cut off, soft voices heard. */
    val naturalListening: Boolean = true,
    /** Live conversation with Gemini Live: a continuous two-way voice stream, like a phone call. */
    val liveVoice: Boolean = true,
    /** If Gemini Live can't start, carry on with the standard engine (off = say why, don't switch). */
    val liveFallback: Boolean = false,
    /** Which Gemini Live model to use; "" = choose automatically. */
    val liveModel: String = "",
    /** Microphone for conversations: "phone", "bluetooth" or "auto" (Bluetooth when connected). The wake word always uses the phone's. */
    val mic: String = "phone",
    /** After a reply, keep listening this long for a follow-up without the wake word (0 = off). */
    val followUpSeconds: Int = 15,
    val effects: Boolean = true,
    val wakeWord: Boolean = false,
    /** The new wake word listener, on trial. Off = the one Spartan has always had. */
    val wakeTrial: Boolean = false,
    val cortanaVoice: String = "",
    val chiefVoice: String = "",
    val cortanaPitch: Float = 1.03f,
    val cortanaRate: Float = 1.0f,
    val chiefPitch: Float = 0.9f,
    val chiefRate: Float = 0.96f,
    /** "natural" = Gemini neural voices (needs a Gemini key; falls back to the phone), "phone" = the phone's TTS. */
    val engine: String = "natural",
    val cortanaNeural: String = "Kore",
    val chiefNeural: String = "Algenib",
    /** Voices in live conversation (the live model's voices can differ from the natural voices); "" = same as natural. */
    val cortanaLive: String = "",
    val chiefLive: String = "",
    /** Character effects strength: 0 off, 1 subtle, 2 full. */
    val fxLevel: Int = 1,
)

class SettingsRepository(private val context: Context, private val secure: SecureStore) {

    private object Keys {
        val openRouterKey = stringPreferencesKey("openrouter_key_enc")
        val geminiKey = stringPreferencesKey("gemini_key_enc")
        val localUrl = stringPreferencesKey("local_server_url")
        val sounds = booleanPreferencesKey("sounds_on")
        val overlay = booleanPreferencesKey("overlay_on")
        val boot = booleanPreferencesKey("boot_animation_on")
        fun choice(role: Role) = stringPreferencesKey("model_${role.name.lowercase()}")
        val speak = booleanPreferencesKey("voice_speak")
        val review = booleanPreferencesKey("voice_review")
        val confirmHf = booleanPreferencesKey("voice_confirm_hf")
        val bargeIn = booleanPreferencesKey("voice_barge_in")
        val naturalListening = booleanPreferencesKey("voice_natural_listening")
        val liveVoice = booleanPreferencesKey("voice_live")
        val liveFallback = booleanPreferencesKey("voice_live_fallback")
        val liveModel = stringPreferencesKey("voice_live_model")
        val mic = stringPreferencesKey("voice_mic")
        val followUp = androidx.datastore.preferences.core.intPreferencesKey("voice_follow_up")
        val fx = booleanPreferencesKey("voice_fx")
        val wake = booleanPreferencesKey("voice_wake")
        val wakeTrial = booleanPreferencesKey("voice_wake_trial")
        val cVoice = stringPreferencesKey("voice_cortana")
        val mVoice = stringPreferencesKey("voice_chief")
        val cPitch = floatPreferencesKey("voice_cortana_pitch2")
        val cRate = floatPreferencesKey("voice_cortana_rate2")
        val mPitch = floatPreferencesKey("voice_chief_pitch2")
        val mRate = floatPreferencesKey("voice_chief_rate2")
        val engine = stringPreferencesKey("voice_engine")
        val cNeural = stringPreferencesKey("voice_cortana_neural")
        val mNeural = stringPreferencesKey("voice_chief_neural")
        val cLive = stringPreferencesKey("voice_cortana_live")
        val mLive = stringPreferencesKey("voice_chief_live")
        val fxLevel = androidx.datastore.preferences.core.intPreferencesKey("voice_fx_level")
        val mailAddress = stringPreferencesKey("mail_address")
        val mailPassword = stringPreferencesKey("mail_password_enc")
        val mailImap = stringPreferencesKey("mail_imap")
        val mailSmtp = stringPreferencesKey("mail_smtp")
        val mailSmtpPort = stringPreferencesKey("mail_smtp_port")
        val mailAlerts = booleanPreferencesKey("mail_important_alerts")
        val mailAccounts = stringPreferencesKey("mail_accounts_enc")
        val secAppLock = booleanPreferencesKey("sec_app_lock")
        val secApprove = booleanPreferencesKey("sec_approve_bio")
        val secVoiceLock = booleanPreferencesKey("sec_voice_lock")
        val secVoiceStrict = floatPreferencesKey("sec_voice_strict")
        val secVoiceTalk = booleanPreferencesKey("sec_voice_talk")
    }

    val settings: Flow<SpartanSettings> = context.dataStore.data.map { it.toSettings() }

    suspend fun current(): SpartanSettings = settings.first()

    private fun Preferences.toSettings() = SpartanSettings(
        openRouterKey = secure.decrypt(this[Keys.openRouterKey] ?: ""),
        geminiKey = secure.decrypt(this[Keys.geminiKey] ?: ""),
        localServerUrl = this[Keys.localUrl] ?: "",
        choices = Role.entries.mapNotNull { role ->
            this[Keys.choice(role)]?.let { ModelChoice.decode(it) }?.let { role to it }
        }.toMap(),
        soundsOn = this[Keys.sounds] ?: true,
        overlayOn = this[Keys.overlay] ?: false,
        bootAnimationOn = this[Keys.boot] ?: true,
        mailAccounts = this[Keys.mailAccounts]?.let { com.masterchief.v2.email.MailConfig.decodeList(secure.decrypt(it)) }
            ?: listOf(
                com.masterchief.v2.email.MailConfig(
                    address = this[Keys.mailAddress] ?: "",
                    password = secure.decrypt(this[Keys.mailPassword] ?: ""),
                    imapHost = this[Keys.mailImap] ?: "",
                    smtpHost = this[Keys.mailSmtp] ?: "",
                    smtpPort = this[Keys.mailSmtpPort]?.toIntOrNull() ?: 465,
                )
            ).filter { it.isSet },
        importantEmailAlerts = this[Keys.mailAlerts] ?: true,
        security = SecuritySettings(
            appLock = this[Keys.secAppLock] ?: false,
            approveWithBiometric = this[Keys.secApprove] ?: true,
            voiceLock = this[Keys.secVoiceLock] ?: false,
            voiceStrictness = this[Keys.secVoiceStrict] ?: 0.5f,
            voiceTalk = this[Keys.secVoiceTalk] ?: true,
        ),
        voice = VoiceSettings().let { d ->
            VoiceSettings(
                speakReplies = this[Keys.speak] ?: d.speakReplies,
                reviewVoice = this[Keys.review] ?: d.reviewVoice,
                confirmHandsFree = this[Keys.confirmHf] ?: d.confirmHandsFree,
                bargeIn = this[Keys.bargeIn] ?: d.bargeIn,
                naturalListening = this[Keys.naturalListening] ?: d.naturalListening,
                liveVoice = this[Keys.liveVoice] ?: d.liveVoice,
                liveFallback = this[Keys.liveFallback] ?: d.liveFallback,
                liveModel = this[Keys.liveModel] ?: d.liveModel,
                mic = this[Keys.mic] ?: d.mic,
                followUpSeconds = this[Keys.followUp] ?: d.followUpSeconds,
                effects = this[Keys.fx] ?: d.effects,
                wakeWord = this[Keys.wake] ?: d.wakeWord,
                wakeTrial = this[Keys.wakeTrial] ?: d.wakeTrial,
                cortanaVoice = this[Keys.cVoice] ?: d.cortanaVoice,
                chiefVoice = this[Keys.mVoice] ?: d.chiefVoice,
                cortanaPitch = this[Keys.cPitch] ?: d.cortanaPitch,
                cortanaRate = this[Keys.cRate] ?: d.cortanaRate,
                chiefPitch = this[Keys.mPitch] ?: d.chiefPitch,
                chiefRate = this[Keys.mRate] ?: d.chiefRate,
                engine = this[Keys.engine] ?: d.engine,
                cortanaNeural = this[Keys.cNeural] ?: d.cortanaNeural,
                chiefNeural = this[Keys.mNeural] ?: d.chiefNeural,
                cortanaLive = this[Keys.cLive] ?: d.cortanaLive,
                chiefLive = this[Keys.mLive] ?: d.chiefLive,
                fxLevel = this[Keys.fxLevel] ?: d.fxLevel,
            )
        },
    )

    suspend fun setApiKey(provider: Provider, key: String) {
        context.dataStore.edit { prefs ->
            when (provider) {
                Provider.OPENROUTER -> prefs[Keys.openRouterKey] = secure.encrypt(key.trim())
                Provider.GEMINI -> prefs[Keys.geminiKey] = secure.encrypt(key.trim())
                Provider.LOCAL -> Unit
            }
        }
    }

    suspend fun setLocalServerUrl(url: String) {
        context.dataStore.edit { it[Keys.localUrl] = url.trim().trimEnd('/') }
    }

    suspend fun setChoice(role: Role, choice: ModelChoice?) {
        context.dataStore.edit { prefs ->
            if (choice == null) prefs.remove(Keys.choice(role)) else prefs[Keys.choice(role)] = choice.encode()
        }
    }

    suspend fun setVoice(v: VoiceSettings) {
        context.dataStore.edit {
            it[Keys.speak] = v.speakReplies
            it[Keys.review] = v.reviewVoice
            it[Keys.confirmHf] = v.confirmHandsFree
            it[Keys.bargeIn] = v.bargeIn
            it[Keys.naturalListening] = v.naturalListening
            it[Keys.liveVoice] = v.liveVoice
            it[Keys.liveFallback] = v.liveFallback
            it[Keys.liveModel] = v.liveModel
            it[Keys.mic] = v.mic
            it[Keys.followUp] = v.followUpSeconds
            it[Keys.fx] = v.effects
            it[Keys.wake] = v.wakeWord
            it[Keys.wakeTrial] = v.wakeTrial
            it[Keys.cVoice] = v.cortanaVoice
            it[Keys.mVoice] = v.chiefVoice
            it[Keys.cPitch] = v.cortanaPitch
            it[Keys.cRate] = v.cortanaRate
            it[Keys.mPitch] = v.chiefPitch
            it[Keys.mRate] = v.chiefRate
            it[Keys.engine] = v.engine
            it[Keys.cNeural] = v.cortanaNeural
            it[Keys.mNeural] = v.chiefNeural
            it[Keys.cLive] = v.cortanaLive
            it[Keys.mLive] = v.chiefLive
            it[Keys.fxLevel] = v.fxLevel
        }
    }

    private suspend fun saveMail(list: List<com.masterchief.v2.email.MailConfig>) {
        context.dataStore.edit {
            it[Keys.mailAccounts] = secure.encrypt(com.masterchief.v2.email.MailConfig.encodeList(list))
            it.remove(Keys.mailAddress); it.remove(Keys.mailPassword); it.remove(Keys.mailImap); it.remove(Keys.mailSmtp); it.remove(Keys.mailSmtpPort)
        }
    }

    /** Adds a mailbox, or updates it if that address is already linked. */
    suspend fun addMail(c: com.masterchief.v2.email.MailConfig) {
        val clean = c.copy(address = c.address.trim(), password = c.password.replace(" ", "").trim(), imapHost = c.imapHost.trim(), smtpHost = c.smtpHost.trim())
        val list = current().mailAccounts
        val i = list.indexOfFirst { it.address.equals(clean.address, true) }
        saveMail(if (i >= 0) list.toMutableList().also { it[i] = clean } else list + clean)
    }

    suspend fun removeMail(address: String) = saveMail(current().mailAccounts.filterNot { it.address.equals(address, true) })

    suspend fun makePrimaryMail(address: String) {
        val list = current().mailAccounts
        val a = list.firstOrNull { it.address.equals(address, true) } ?: return
        saveMail(listOf(a) + (list - a))
    }

    suspend fun setSecurity(sec: SecuritySettings) = context.dataStore.edit {
        it[Keys.secAppLock] = sec.appLock
        it[Keys.secApprove] = sec.approveWithBiometric
        it[Keys.secVoiceLock] = sec.voiceLock
        it[Keys.secVoiceStrict] = sec.voiceStrictness
        it[Keys.secVoiceTalk] = sec.voiceTalk
    }

    suspend fun setImportantEmailAlerts(on: Boolean) = context.dataStore.edit { it[Keys.mailAlerts] = on }

    suspend fun setSounds(on: Boolean) = context.dataStore.edit { it[Keys.sounds] = on }
    suspend fun setOverlay(on: Boolean) = context.dataStore.edit { it[Keys.overlay] = on }
    suspend fun setBootAnimation(on: Boolean) = context.dataStore.edit { it[Keys.boot] = on }
}
