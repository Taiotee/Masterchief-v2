package com.masterchief.v2.ai

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

interface AiProvider {
    suspend fun listModels(): List<ModelInfo>
    suspend fun chat(modelId: String, system: String, history: List<ChatMessage>): String
}

private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

/** OpenAI-style chat API, shared by OpenRouter and local servers (Ollama, LM Studio). */
private fun openAiMessages(system: String, history: List<ChatMessage>) = buildJsonArray {
    add(buildJsonObject { put("role", "system"); put("content", system) })
    history.forEach { m ->
        add(buildJsonObject { put("role", if (m.fromUser) "user" else "assistant"); put("content", m.text) })
    }
}

private fun openAiReplyText(reply: JsonObject): String {
    val choice = reply["choices"]?.jsonArray?.firstOrNull()?.jsonObject
        ?: throw AiException("The model returned no answer")
    val content = choice["message"]?.jsonObject?.get("content")
    val text = when (content) {
        is JsonPrimitive -> content.contentOrNull
        is JsonArray -> content.mapNotNull { (it as? JsonObject)?.str("text") }.joinToString("")
        else -> null
    }
    return text?.trim().takeUnless { it.isNullOrEmpty() } ?: throw AiException("The model returned an empty answer")
}

class OpenRouterProvider(private val apiKey: String) : AiProvider {
    private val base = "https://openrouter.ai/api/v1"
    private val headers
        get() = mapOf(
            "Authorization" to "Bearer $apiKey",
            "HTTP-Referer" to "https://github.com/Taiotee/masterchief-v2",
            "X-Title" to "Spartan OS",
        )

    override suspend fun listModels(): List<ModelInfo> {
        val data = Http.get("$base/models", headers).jsonObject["data"]?.jsonArray ?: return emptyList()
        return data.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val id = o.str("id") ?: return@mapNotNull null
            val pricing = o["pricing"] as? JsonObject
            val modalities = (o["architecture"] as? JsonObject)?.get("input_modalities") as? JsonArray
            ModelInfo(
                provider = Provider.OPENROUTER,
                id = id,
                name = o.str("name") ?: id,
                contextLength = (o["context_length"] as? JsonPrimitive)?.intOrNull,
                promptPricePerM = pricing?.str("prompt")?.toDoubleOrNull()?.times(1_000_000),
                completionPricePerM = pricing?.str("completion")?.toDoubleOrNull()?.times(1_000_000),
                vision = modalities?.any { (it as? JsonPrimitive)?.contentOrNull == "image" } == true,
            )
        }.sortedBy { it.name.lowercase() }
    }

    override suspend fun chat(modelId: String, system: String, history: List<ChatMessage>): String {
        val body = buildJsonObject {
            put("model", modelId)
            put("messages", openAiMessages(system, history))
        }
        return openAiReplyText(Http.post("$base/chat/completions", body, headers).jsonObject)
    }
}

class GeminiProvider(private val apiKey: String) : AiProvider {
    private val base = "https://generativelanguage.googleapis.com/v1beta"
    private val headers get() = mapOf("x-goog-api-key" to apiKey)

    override suspend fun listModels(): List<ModelInfo> {
        val models = Http.get("$base/models?pageSize=1000", headers).jsonObject["models"]?.jsonArray
            ?: return emptyList()
        return models.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val methods = (o["supportedGenerationMethods"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            if (methods != null && "generateContent" !in methods) return@mapNotNull null
            val id = o.str("name")?.removePrefix("models/") ?: return@mapNotNull null
            ModelInfo(
                provider = Provider.GEMINI,
                id = id,
                name = o.str("displayName") ?: id,
                contextLength = (o["inputTokenLimit"] as? JsonPrimitive)?.intOrNull,
                vision = true,
            )
        }.sortedBy { it.name.lowercase() }
    }

    override suspend fun chat(modelId: String, system: String, history: List<ChatMessage>): String {
        val body = buildJsonObject {
            put("systemInstruction", buildJsonObject {
                put("parts", buildJsonArray { add(buildJsonObject { put("text", system) }) })
            })
            put("contents", buildJsonArray {
                history.forEach { m ->
                    add(buildJsonObject {
                        put("role", if (m.fromUser) "user" else "model")
                        put("parts", buildJsonArray { add(buildJsonObject { put("text", m.text) }) })
                    })
                }
            })
        }
        val reply = Http.post("$base/models/$modelId:generateContent", body, headers).jsonObject
        val candidate = reply["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
        if (candidate == null) {
            val blocked = (reply["promptFeedback"] as? JsonObject)?.str("blockReason")
            throw AiException(if (blocked != null) "Gemini blocked the request ($blocked)" else "Gemini returned no answer")
        }
        val parts = (candidate["content"] as? JsonObject)?.get("parts") as? JsonArray
        val text = parts?.mapNotNull { p ->
            val po = p as? JsonObject ?: return@mapNotNull null
            if ((po["thought"] as? JsonPrimitive)?.contentOrNull == "true") null else po.str("text")
        }?.joinToString("")?.trim()
        return text.takeUnless { it.isNullOrEmpty() } ?: throw AiException("Gemini returned an empty answer")
    }
}

/**
 * A local AI server on your own Wi-Fi (Ollama, LM Studio, llama.cpp server …),
 * using the OpenAI-compatible endpoints they all provide.
 */
class LocalServerProvider(rawUrl: String) : AiProvider {
    private val base = rawUrl.trim().trimEnd('/').removeSuffix("/v1").let {
        if (it.startsWith("http://") || it.startsWith("https://")) it else "http://$it"
    } + "/v1"

    override suspend fun listModels(): List<ModelInfo> {
        val data = Http.get("$base/models").jsonObject["data"]?.jsonArray ?: return emptyList()
        return data.mapNotNull { el ->
            val id = (el as? JsonObject)?.str("id") ?: return@mapNotNull null
            ModelInfo(Provider.LOCAL, id, id, promptPricePerM = 0.0, completionPricePerM = 0.0)
        }.sortedBy { it.name.lowercase() }
    }

    override suspend fun chat(modelId: String, system: String, history: List<ChatMessage>): String {
        val body = buildJsonObject {
            put("model", modelId)
            put("messages", openAiMessages(system, history))
            put("stream", false)
        }
        return openAiReplyText(Http.post("$base/chat/completions", body).jsonObject)
    }
}

@Suppress("unused")
private fun JsonPrimitive.asDouble(): Double? = doubleOrNull ?: contentOrNull?.toDoubleOrNull()
