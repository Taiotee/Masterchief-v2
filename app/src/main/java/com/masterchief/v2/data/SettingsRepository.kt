package com.masterchief.v2.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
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

class SettingsRepository(private val context: Context, private val secure: SecureStore) {

    private object Keys {
        val openRouterKey = stringPreferencesKey("openrouter_key_enc")
        val geminiKey = stringPreferencesKey("gemini_key_enc")
        val localUrl = stringPreferencesKey("local_server_url")
        val sounds = booleanPreferencesKey("sounds_on")
        val overlay = booleanPreferencesKey("overlay_on")
        val boot = booleanPreferencesKey("boot_animation_on")
        fun choice(role: Role) = stringPreferencesKey("model_${role.name.lowercase()}")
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

    suspend fun setSounds(on: Boolean) = context.dataStore.edit { it[Keys.sounds] = on }
    suspend fun setOverlay(on: Boolean) = context.dataStore.edit { it[Keys.overlay] = on }
    suspend fun setBootAnimation(on: Boolean) = context.dataStore.edit { it[Keys.boot] = on }
}
