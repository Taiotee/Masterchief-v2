package com.masterchief.v2.ai

enum class Provider(val label: String) {
    OPENROUTER("OpenRouter"),
    GEMINI("Google Gemini"),
    LOCAL("Local AI"),
}

/** Which job a model is used for. Each role can use a different provider and model. */
enum class Role(val label: String, val description: String) {
    CORTANA("Cortana — mind", "Conversation, reasoning, advice and planning"),
    CHIEF("Master Chief — operator", "Carrying out actions and multi-step missions"),
    QUICK("Quick thought", "Fast, cheap jobs: sorting, short replies, checks"),
    BACKUP("Backup", "Used automatically when the main model fails"),
}

data class ModelChoice(val provider: Provider, val modelId: String, val label: String) {
    fun encode(): String = listOf(provider.name, modelId, label).joinToString(SEP)

    companion object {
        private const val SEP = "\u001F"
        fun decode(raw: String): ModelChoice? {
            val parts = raw.split(SEP)
            if (parts.size < 2) return null
            val provider = runCatching { Provider.valueOf(parts[0]) }.getOrNull() ?: return null
            return ModelChoice(provider, parts[1], parts.getOrElse(2) { parts[1] })
        }
    }
}

data class ModelInfo(
    val provider: Provider,
    val id: String,
    val name: String,
    val contextLength: Int? = null,
    /** US dollars per million input tokens, when the provider reports it. */
    val promptPricePerM: Double? = null,
    val completionPricePerM: Double? = null,
    val vision: Boolean = false,
) {
    val isFree: Boolean get() = promptPricePerM == 0.0 && completionPricePerM == 0.0
    fun toChoice() = ModelChoice(provider, id, name)
}

/** [setting]: a Systems panel id (e.g. VOICE) when the reply carries an "Open Systems → …" button. */
data class ChatMessage(
    val fromUser: Boolean,
    val text: String,
    val meta: String? = null,
    val images: List<String> = emptyList(),
    val setting: String? = null,
    /** "key=old;…" when the reply changed settings: its Undo button puts these values back. */
    val undo: String? = null,
    val time: Long = System.currentTimeMillis(),
)

data class AiReply(val text: String, val model: ModelChoice, val usedBackup: Boolean)

open class AiException(message: String) : Exception(message)

/** The service couldn't be reached, or didn't answer in time. */
class NoConnection(message: String) : AiException(message)
