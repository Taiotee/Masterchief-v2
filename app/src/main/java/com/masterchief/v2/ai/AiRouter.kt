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

    /** Tools the model may call, the code that runs them, and a callback for each one used. */
    class ToolKit(val specs: List<ToolSpec>, val exec: ToolExecutor, val onTool: (String) -> Unit)

    private suspend fun run(p: AiProvider, modelId: String, system: String, history: List<ChatMessage>, kit: ToolKit?): String {
        if (kit == null || kit.specs.isEmpty()) return p.chat(modelId, system, history)
        return try {
            p.chatWithTools(modelId, system, history, kit.specs, kit.exec, kit.onTool)
        } catch (e: AiException) {
            // Some models cannot call tools: answer without them rather than fail.
            val m = e.message.orEmpty().lowercase()
            if ("tool" in m || "function" in m) p.chat(modelId, system, history) else throw e
        }
    }

    suspend fun chat(role: Role, system: String, history: List<ChatMessage>, kit: ToolKit? = null): AiReply {
        val s = settings.current()
        val primary = s.choices[role] ?: s.choices[Role.CORTANA]
        val backup = s.choices[Role.BACKUP]?.takeIf { it != primary }
        if (primary == null && backup == null) {
            throw AiException("No AI model selected yet. Open Settings → AI Core and pick a model for Cortana.")
        }
        if (primary != null) {
            try {
                val text = run(providerFor(primary.provider, s), primary.modelId, system, history, kit)
                return AiReply(text, primary, usedBackup = false)
            } catch (e: Exception) {
                if (backup == null) throw e
            }
        }
        val text = run(providerFor(backup!!.provider, s), backup.modelId, system, history, kit)
        return AiReply(text, backup, usedBackup = primary != null)
    }
}
