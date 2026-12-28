package com.masterchief.v2.ai

import com.masterchief.v2.data.SettingsRepository
import com.masterchief.v2.data.SpartanSettings
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Picks the provider and model for each role, with automatic fallback to the backup model. */
class AiRouter(private val settings: SettingsRepository) {

    fun providerFor(provider: Provider, s: SpartanSettings): AiProvider {
        val api = ApiSwitch.forProvider(provider)
        if (!ApiSwitch.on(api)) throw AiException("${api.label} is switched off (Systems → AI & memory → Connections)")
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
                "⚠ The model $modelId can't use phone tools, so nothing was done on the phone. Pick a model that supports tools in " +
                    "Systems → AI & memory → AI Core.\n\n" + p.chat(modelId, honest, history)
            } else throw e
        }
    }

    /** What one request has already done on the phone, so a backup model continues it instead of starting again. */
    private class Progress(private val kit: ToolKit) {
        val steps = mutableListOf<String>()
        private val sent = mutableSetOf<String>()
        private var handedOver = false

        private fun norm(t: String) = t.lowercase().filter { it.isLetterOrDigit() }

        /** What this call would send or save, or null if repeating it does no harm. */
        private fun once(name: String, args: JsonObject): String? {
            fun a(k: String) = (args[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
            return when (name) {
                "send_in_app" -> "message " + norm(a("text").ifBlank { com.masterchief.v2.screen.Mission.lastTyped })
                "type_text" -> if (a("submit") == "true") "message " + norm(a("text")) else null
                "send_email", "reply_email" -> "email " + norm(a("to") + a("id") + a("body"))
                "reply_to_notification", "send_text", "set_reminder", "set_alarm" -> name + " " + norm(args.values.joinToString(" "))
                else -> null
            }
        }

        fun kit() = ToolKit(kit.specs, { name, args ->
            val key = once(name, args)
            if (handedOver && key != null && key in sent)
                "ALREADY DONE earlier in this request, so it was NOT repeated. Carry on with whatever is left, or report."
            else {
                val r = kit.exec(name, args)
                steps += "$name ${args.toString().take(200)} → ${r.replace('\n', ' ').take(200)}"
                val ok = if (name in setOf("send_in_app", "type_text", "send_text")) r.startsWith("WAITING") else !r.startsWith("Missing")
                if (key != null && ok) sent += key
                r
            }
        }, kit.onTool)

        /** Told to the backup model: what's been done, so it only does the rest. */
        fun handOver(): String {
            handedOver = true
            if (steps.isEmpty()) return ""
            return "\n\nCONTINUING A REQUEST: another model began the user's latest request and stopped partway. These steps have " +
                "ALREADY been done on the phone:\n" + steps.takeLast(25).joinToString("\n") { "- $it" } +
                "\nDo NOT start again and NEVER send, save or submit anything twice. Look at where things stand (read_screen for work " +
                "in an app), do only what is left, then report."
        }
    }

    /** Asks the Cortana model (then the backup) to look at an image. */
    suspend fun vision(prompt: String, jpeg: ByteArray): String {
        val s = settings.current()
        val tries = listOfNotNull(s.choices[Role.CORTANA], s.choices[Role.BACKUP]).distinct()
        if (tries.isEmpty()) throw AiException("No AI model selected yet")
        var last: Exception? = null
        for (c in tries) {
            try { return providerFor(c.provider, s).vision(c.modelId, prompt, jpeg) } catch (e: StoppedByUser) { throw e } catch (e: Exception) { last = e }
        }
        throw AiException("Couldn't look at the image (${last?.message}). Pick a model that can see images, e.g. a Gemini or GPT-4o model.")
    }

    /** Does this role's model live on the internet (rather than on the user's own Wi-Fi)? */
    suspend fun needsInternet(role: Role): Boolean {
        val s = settings.current()
        return listOfNotNull(s.choices[role] ?: s.choices[Role.CORTANA], s.choices[Role.BACKUP]).none { it.provider == Provider.LOCAL }
    }

    suspend fun chat(role: Role, instructions: String, history: List<ChatMessage>, kit: ToolKit? = null): AiReply {
        val system = instructions + com.masterchief.v2.conversation.English.RULE
        val s = settings.current()
        val primary = s.choices[role] ?: s.choices[Role.CORTANA]
        val backup = s.choices[Role.BACKUP]?.takeIf { it != primary }
        if (primary == null && backup == null) {
            throw AiException("No AI model selected yet. Open Settings → AI Core and pick a model for Cortana.")
        }
        val inChars = system.length + history.sumOf { it.text.length }
        val progress = kit?.let { Progress(it) }
        val tracked = progress?.kit()
        if (primary != null) {
            try {
                val text = run(providerFor(primary.provider, s), primary.modelId, system, history, tracked)
                com.masterchief.v2.extras.Rampancy.record(role.name, primary.label, inChars, text.length, ok = true, backup = false)
                return AiReply(text, primary, usedBackup = false)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: StoppedByUser) {
                throw e
            } catch (e: Exception) {
                com.masterchief.v2.extras.Rampancy.record(role.name, primary.label, inChars, 0, ok = false, backup = false)
                if (backup == null) throw e
            }
        }
        val b = backup!!
        val text = try {
            run(providerFor(b.provider, s), b.modelId, system + progress?.handOver().orEmpty(), history, tracked)
        } catch (e: StoppedByUser) {
            throw e
        } catch (e: Exception) {
            com.masterchief.v2.extras.Rampancy.record(role.name, b.label, inChars, 0, ok = false, backup = true); throw e
        }
        com.masterchief.v2.extras.Rampancy.record(role.name, b.label, inChars, text.length, ok = true, backup = true)
        return AiReply(text, b, usedBackup = primary != null)
    }
}
