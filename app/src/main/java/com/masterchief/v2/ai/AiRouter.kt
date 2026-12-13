package com.masterchief.v2.ai

import com.masterchief.v2.data.SettingsRepository
import com.masterchief.v2.data.SpartanSettings

/** Picks the provider and model for each role, with automatic fallback to the backup model. */
class AiRouter(private val settings: SettingsRepository) {

    fun providerFor(provider: Provider, s: SpartanSettings): AiProvider = when (provider) {
        Provider.OPENROUTER -> {
            if (s.openRouterKey.isBlank()) throw AiException("Add your OpenRouter API key in Settings")
            OpenRouterProvider(s.openRouterKey)
        }
        Provider.GEMINI -> {
            if (s.geminiKey.isBlank()) throw AiException("Add your Gemini API key in Settings")
            GeminiProvider(s.geminiKey)
        }
        Provider.LOCAL -> {
            if (s.localServerUrl.isBlank()) throw AiException("Add your local AI server address in Settings")
            LocalServerProvider(s.localServerUrl)
        }
    }

    suspend fun listModels(provider: Provider): List<ModelInfo> =
        providerFor(provider, settings.current()).listModels()

    suspend fun chat(role: Role, system: String, history: List<ChatMessage>): AiReply {
        val s = settings.current()
        val primary = s.choices[role] ?: s.choices[Role.CORTANA]
        val backup = s.choices[Role.BACKUP]?.takeIf { it != primary }
        if (primary == null && backup == null) {
            throw AiException("No AI model selected yet. Open Settings → AI Core and pick a model for Cortana.")
        }
        if (primary != null) {
            try {
                val text = providerFor(primary.provider, s).chat(primary.modelId, system, history)
                return AiReply(text, primary, usedBackup = false)
            } catch (e: Exception) {
                if (backup == null) throw e
            }
        }
        val text = providerFor(backup!!.provider, s).chat(backup.modelId, system, history)
        return AiReply(text, backup, usedBackup = primary != null)
    }
}
