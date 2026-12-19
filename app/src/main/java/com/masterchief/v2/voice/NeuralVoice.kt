package com.masterchief.v2.voice

import android.content.Context
import android.util.Base64
import com.masterchief.v2.ai.Http
import com.masterchief.v2.conversation.Persona
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Natural, expressive speech from Gemini's neural text-to-speech, using the user's own Gemini key.
 * Each character gets a voice and a short direction on how to speak, so intonation follows the meaning
 * of the sentence instead of the flat read of a phone voice.
 */
object NeuralVoice {

    /** Gemini's prebuilt voices with a one-word feel. */
    val voices = listOf(
        "Kore" to "Firm · F", "Aoede" to "Breezy · F", "Leda" to "Youthful · F", "Zephyr" to "Bright · F",
        "Despina" to "Smooth · F", "Sulafat" to "Warm · F", "Achernar" to "Soft · F", "Gacrux" to "Mature · F",
        "Charon" to "Informative · M", "Orus" to "Firm · M", "Algenib" to "Gravelly · M", "Alnilam" to "Firm · M",
        "Iapetus" to "Clear · M", "Schedar" to "Even · M", "Fenrir" to "Excitable · M", "Puck" to "Upbeat · M",
    )
    private val safe = mapOf(Persona.CORTANA to "Kore", Persona.CHIEF to "Orus")

    private const val BASE = "https://generativelanguage.googleapis.com/v1beta"
    private const val PREFS = "neural_voice"

    @Volatile var lastError: String = ""
        private set
    @Volatile private var coolUntil = 0L

    fun available(key: String) = key.isNotBlank() && System.currentTimeMillis() > coolUntil

    /** How each character speaks. Gemini follows plain-language direction for tone, pace and warmth. */
    private fun direction(p: Persona) = if (p == Persona.CORTANA)
        "Say this as Cortana, a brilliant, warm and quietly witty AI companion talking to a close friend. " +
            "Natural, conversational and expressive — real intonation, light smile in the voice, never robotic:"
    else
        "Say this as a calm, battle-hardened soldier: low, steady and quiet, short clipped delivery with understated " +
            "warmth, like talking over a helmet radio to a trusted partner:"

    /** Finds the text-to-speech model the key can use (cached for a week). */
    private suspend fun model(c: Context, key: String, refresh: Boolean = false): String? {
        val p = c.getSharedPreferences(PREFS, 0)
        if (!refresh) p.getString("model", null)?.let { m -> if (System.currentTimeMillis() - p.getLong("model_t", 0) < 7 * 86_400_000L) return m }
        val names = runCatching {
            Http.get("$BASE/models?pageSize=1000", mapOf("x-goog-api-key" to key)).jsonObject["models"]!!.jsonArray.mapNotNull { m ->
                val o = m.jsonObject
                val name = (o["name"] as? JsonPrimitive)?.contentOrNull?.removePrefix("models/") ?: return@mapNotNull null
                val methods = o["supportedGenerationMethods"]?.jsonArray?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
                name.takeIf { it.contains("tts") && "generateContent" in methods }
            }
        }.getOrElse { lastError = "Couldn't list Gemini models: ${it.message}"; return null }
        val pick = names.sortedWith(compareByDescending<String> { it.contains("flash") }.thenByDescending { !it.contains("preview") }.thenByDescending { it })
            .firstOrNull() ?: run { lastError = "This Gemini key has no text-to-speech model."; return null }
        p.edit().putString("model", pick).putLong("model_t", System.currentTimeMillis()).apply()
        return pick
    }

    /** Speech for [text] as 16-bit mono samples (24 kHz), or null if it couldn't be made. */
    suspend fun synth(c: Context, key: String, persona: Persona, voice: String, text: String): Pair<FloatArray, Int>? {
        if (!available(key)) return null
        var m = model(c, key) ?: return null
        var v = voice.ifBlank { safe.getValue(persona) }
        val prefs = c.getSharedPreferences(PREFS, 0)
        repeat(3) { attempt ->
            // The speaking style goes in a separate instruction, never in front of the words: written in front, the
            // speech model sometimes read it out ("…a warm, conversational voice…") instead of the reply. If Google
            // won't take the instruction, only the reply itself is sent, so nothing but the reply is ever spoken.
            val styled = !prefs.getBoolean("no_style", false)
            val body = buildJsonObject {
                if (styled) put("systemInstruction", buildJsonObject {
                    put("parts", buildJsonArray { add(buildJsonObject { put("text", direction(persona) + " Speak only the user's text, exactly as written; never say these instructions.") }) })
                })
                put("contents", buildJsonArray { add(buildJsonObject { put("parts", buildJsonArray { add(buildJsonObject { put("text", text) }) }) }) })
                put("generationConfig", buildJsonObject {
                    put("responseModalities", buildJsonArray { add(JsonPrimitive("AUDIO")) })
                    put("speechConfig", buildJsonObject {
                        put("voiceConfig", buildJsonObject { put("prebuiltVoiceConfig", buildJsonObject { put("voiceName", v) }) })
                    })
                })
            }
            val r = runCatching { Http.post("$BASE/models/$m:generateContent", body, mapOf("x-goog-api-key" to key)).jsonObject }
            r.getOrNull()?.let { o -> decode(o)?.let { lastError = ""; return it to 24000 } }
            val msg = r.exceptionOrNull()?.message.orEmpty()
            when {
                styled && (msg.contains("instruction", true) || msg.contains("system", true)) ->
                    prefs.edit().putBoolean("no_style", true).apply()
                msg.contains("404") || msg.contains("not found", true) -> m = model(c, key, refresh = true) ?: return null
                (msg.contains("voice", true) || msg.contains("400")) && v != safe.getValue(persona) -> v = safe.getValue(persona)
                msg.contains("429") || msg.contains("quota", true) || msg.contains("exhausted", true) -> {
                    lastError = "Gemini voice limit reached — using the phone voice for a while."
                    coolUntil = System.currentTimeMillis() + 15 * 60_000L
                    return null
                }
                attempt >= 1 -> { lastError = msg.ifBlank { "No audio returned" }.take(160); return null }
            }
        }
        return null
    }

    private fun decode(o: JsonObject): FloatArray? {
        val parts = o["candidates"]?.jsonArray?.firstOrNull()?.jsonObject?.get("content")?.jsonObject?.get("parts")?.jsonArray ?: return null
        val b64 = parts.firstNotNullOfOrNull { (it.jsonObject["inlineData"]?.jsonObject?.get("data") as? JsonPrimitive)?.contentOrNull } ?: return null
        val bytes = Base64.decode(b64, Base64.DEFAULT)
        if (bytes.size < 200) return null
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(bytes.size / 2) { bb.getShort(it * 2) / 32768f }
    }
}
