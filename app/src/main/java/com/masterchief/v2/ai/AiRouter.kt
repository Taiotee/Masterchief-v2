package com.masterchief.v2.ai

import com.masterchief.v2.data.SettingsRepository
import com.masterchief.v2.data.SpartanSettings

/** Picks the provider and model for each role, with automatic fallback to the backup model. */
class AiRouter(private val settings: SettingsRepository) {

    fun providerFor(provider: Provider, s: SpartanSettings): AiProvider {
        val api = ApiSwitch.forProvider(provider)
        if (!ApiSwitch.on(api)) throw AiException("${api.label} is switched off (Systems → Connections)")
        return connect(provider, s)
    }

    private fun connect(provider: Provider, s: SpartanSettings): AiProvider = when (provider) {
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
            // Some models cannot call tools: answer without them rather than fail, but honestly: the model is told it
            // can't act, and the user is told why nothing happened on the phone.
            val m = e.message.orEmpty().lowercase()
            if ("tool" in m || "function" in m) {
                val honest = system + "\n\nIMPORTANT: phone tools are NOT available for this answer. You cannot open apps, tap, " +
                    "send, set or change anything. Never say or suggest you did; if asked to act, say you can't right now."
                "⚠ The model $modelId can't use phone tools, so I couldn't act on the phone. Pick a model that supports tools " +
                    "(e.g. a Gemini, GPT-4o or Claude model) in Systems → AI Core.\n\n" + p.chat(modelId, honest, history)
            } else throw e
        }
    }

    /** Asks the Cortana model (then the backup) to look at an image. */
    suspend fun vision(prompt: String, jpeg: ByteArray): String {
        val s = settings.current()
        val tries = listOfNotNull(s.choices[Role.CORTANA], s.choices[Role.BACKUP]).distinct()
        if (tries.isEmpty()) throw AiException("No AI model selected yet")
        var last: Exception? = null
        for (c in tries) {
            try { return providerFor(c.provider, s).vision(c.modelId, prompt, jpeg) } catch (e: Exception) { last = e }
        }
        throw AiException("Couldn't look at the image (${last?.message}). Pick a model that can see images, e.g. a Gemini or GPT-4o model.")
    }

    suspend fun chat(role: Role, system: String, history: List<ChatMessage>, kit: ToolKit? = null): AiReply {
        val s = settings.current()
        val primary = s.choices[role] ?: s.choices[Role.CORTANA]
        val backup = s.choices[Role.BACKUP]?.takeIf { it != primary }
        if (primary == null && backup == null) {
            throw AiException("No AI model selected yet. Open Settings → AI Core and pick a model for Cortana.")
        }
        val inChars = system.length + history.sumOf { it.text.length }
        if (primary != null) {
            try {
                val text = run(providerFor(primary.provider, s), primary.modelId, system, history, kit)
                com.masterchief.v2.extras.Rampancy.record(role.name, primary.label, inChars, text.length, ok = true, backup = false)
                return AiReply(text, primary, usedBackup = false)
            } catch (e: Exception) {
                com.masterchief.v2.extras.Rampancy.record(role.name, primary.label, inChars, 0, ok = false, backup = false)
                if (backup == null) throw e
            }
        }
        val b = backup!!
        val text = try {
            run(providerFor(b.provider, s), b.modelId, system, history, kit)
        } catch (e: Exception) {
            com.masterchief.v2.extras.Rampancy.record(role.name, b.label, inChars, 0, ok = false, backup = true); throw e
        }
        com.masterchief.v2.extras.Rampancy.record(role.name, b.label, inChars, text.length, ok = true, backup = true)
        return AiReply(text, b, usedBackup = primary != null)
    }
}
