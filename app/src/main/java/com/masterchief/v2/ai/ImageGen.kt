package com.masterchief.v2.ai

import android.util.Base64
import com.masterchief.v2.data.SpartanSettings
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** Generates images with Gemini's image model, directly or through OpenRouter. */
object ImageGen {

    const val GEMINI_MODEL = "gemini-2.5-flash-image"
    const val OPENROUTER_MODEL = "google/gemini-2.5-flash-image"

    const val PROMPT_CHIEF = "Photorealistic studio portrait, front view, of a futuristic super-soldier's armored " +
        "combat helmet: olive-green military power armor with scuffed, battle-worn metal plates and panel seams, " +
        "a large wraparound reflective gold-orange visor mirroring a distant battlefield sky, dark grey metal ear " +
        "modules and a angular breather on the chin. Cinematic rim lighting, dark smoky background, shallow depth " +
        "of field, ultra detailed, 8k, octane render, centered, square composition."

    const val PROMPT_CORTANA = "Photorealistic portrait of a female artificial intelligence appearing as a " +
        "translucent blue hologram: elegant face in three-quarter view, short sleek hair, glowing cyan skin with " +
        "streams of tiny purple and white data glyphs and circuitry flowing across it, soft volumetric light, " +
        "faint scan lines, projected above a sci-fi holo table in a dark starship bridge. Cinematic, ultra " +
        "detailed, 8k, centered, square composition."

    fun available(s: SpartanSettings): Provider? = when {
        s.geminiKey.isNotBlank() -> Provider.GEMINI
        s.openRouterKey.isNotBlank() -> Provider.OPENROUTER
        else -> null
    }

    /** [aspect] e.g. "9:16" for a tall picture (null = the model's default, square). */
    suspend fun generate(s: SpartanSettings, provider: Provider, model: String, prompt: String, aspect: String? = null): ByteArray = when (provider) {
        Provider.GEMINI -> try { gemini(s.geminiKey, model, prompt, aspect) } catch (e: AiException) {
            if (aspect != null && "aspect" in e.message.orEmpty().lowercase() || aspect != null && "imageconfig" in e.message.orEmpty().lowercase()) gemini(s.geminiKey, model, prompt, null) else throw e
        }
        Provider.OPENROUTER -> try { openRouter(s.openRouterKey, model, prompt, aspect) } catch (e: AiException) {
            if (aspect != null) openRouter(s.openRouterKey, model, prompt, null) else throw e
        }
        Provider.LOCAL -> throw AiException("Image generation needs Gemini or OpenRouter")
    }

    private suspend fun gemini(key: String, model: String, prompt: String, aspect: String? = null): ByteArray {
        val body = buildJsonObject {
            put("contents", buildJsonArray {
                add(buildJsonObject { put("parts", buildJsonArray { add(buildJsonObject { put("text", prompt) }) }) })
            })
            put("generationConfig", buildJsonObject {
                put("responseModalities", buildJsonArray { add(JsonPrimitive("TEXT")); add(JsonPrimitive("IMAGE")) })
                if (aspect != null) put("imageConfig", buildJsonObject { put("aspectRatio", aspect) })
            })
        }
        val reply = Http.post(
            "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent",
            body, mapOf("x-goog-api-key" to key)
        ).jsonObject
        val parts = reply["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("content")?.jsonObject?.get("parts") as? JsonArray
        val data = parts?.firstNotNullOfOrNull { p ->
            val o = p as? JsonObject ?: return@firstNotNullOfOrNull null
            val inline = (o["inlineData"] ?: o["inline_data"]) as? JsonObject
            (inline?.get("data") as? JsonPrimitive)?.contentOrNull
        } ?: throw AiException("Gemini did not return an image. Try again or adjust the prompt.")
        return Base64.decode(data, Base64.DEFAULT)
    }

    private suspend fun openRouter(key: String, model: String, prompt: String, aspect: String? = null): ByteArray {
        val body = buildJsonObject {
            put("model", model)
            put("messages", buildJsonArray {
                add(buildJsonObject { put("role", "user"); put("content", prompt) })
            })
            put("modalities", buildJsonArray { add(JsonPrimitive("image")); add(JsonPrimitive("text")) })
            if (aspect != null) put("image_config", buildJsonObject { put("aspect_ratio", aspect) })
        }
        val reply = Http.post(
            "https://openrouter.ai/api/v1/chat/completions", body,
            mapOf("Authorization" to "Bearer $key", "X-Title" to "Spartan OS")
        ).jsonObject
        val message = reply["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("message") as? JsonObject
        val url = (message?.get("images") as? JsonArray)?.firstNotNullOfOrNull { img ->
            ((img as? JsonObject)?.get("image_url") as? JsonObject)?.get("url")?.let { (it as? JsonPrimitive)?.contentOrNull }
        } ?: throw AiException("This model did not return an image. Use an image model such as $OPENROUTER_MODEL.")
        val b64 = url.substringAfter("base64,", url)
        return Base64.decode(b64, Base64.DEFAULT)
    }
}
