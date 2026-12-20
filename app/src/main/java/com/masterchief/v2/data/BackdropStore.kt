package com.masterchief.v2.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.ai.AiException
import com.masterchief.v2.ai.Http
import com.masterchief.v2.ai.ImageGen
import com.masterchief.v2.ai.Provider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.io.File

/**
 * Full-screen backdrops behind each main screen: the user's own picture, an original AI-generated one, or
 * (by default) the Cortana / Chief portrait as a soft ambient glow.
 */
object BackdropStore {
    enum class Screen(val label: String, val persona: PortraitOwner, val prompt: String) {
        COMMAND(
            "Command", PortraitOwner.CHIEF,
            "an original futuristic armored super-soldier standing tall in a dark starship command center, olive-green battle-worn " +
                "power armor with scuffed plates, reflective gold visor, rifle held low, blue holographic tactical displays glowing behind"
        ),
        CORTANA(
            "Cortana", PortraitOwner.CORTANA,
            "an original elegant female artificial intelligence appearing as a tall translucent blue-violet hologram, streams of " +
                "glowing data glyphs flowing across her, standing above a holo-projector in a dark starship bridge"
        ),
        CHIEF(
            "Chief", PortraitOwner.CHIEF,
            "an original armored super-soldier in olive-green power armor with a gold visor walking out of smoke on a battlefield at dusk, " +
                "embers in the air, full body, low camera angle, heroic"
        ),
        WEB(
            "Web", PortraitOwner.CORTANA,
            "a dark space-station observation deck overlooking a blue planet at night, glowing cyan data network lines and nodes " +
                "spreading across the planet's surface, holographic panels floating in the foreground"
        ),
        SYSTEMS(
            "Systems", PortraitOwner.CHIEF,
            "a dark futuristic armory and engineering bay, an empty olive-green suit of power armor on a maintenance rack, cyan " +
                "diagnostic holograms and schematics floating around it, cables and soft rim light"
        ),
    }

    private const val PREFS = "backdrops"
    private val _version = MutableStateFlow(0)
    /** Bumps whenever a backdrop or a backdrop setting changes. */
    val version: StateFlow<Int> = _version

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, 0)
    private fun file(c: Context, s: Screen) = File(c.filesDir, "backdrop_${s.name.lowercase()}.jpg")

    fun on(c: Context) = prefs(c).getBoolean("on", true)
    fun setOn(c: Context, v: Boolean) { prefs(c).edit().putBoolean("on", v).apply(); _version.value++ }

    /** How much the picture is darkened under the panels, 0 (bright) … 1 (dark). */
    fun dim(c: Context) = prefs(c).getFloat("dim", 0.3f)
    fun setDim(c: Context, v: Float) { prefs(c).edit().putFloat("dim", v.coerceIn(0f, 0.9f)).apply(); _version.value++ }

    fun hasCustom(c: Context, s: Screen) = file(c, s).exists()

    private val cache = HashMap<Screen, Pair<Long, Bitmap>>()

    /** The custom backdrop for [s], or null to use the persona portrait glow. */
    fun load(c: Context, s: Screen): Bitmap? {
        val f = file(c, s)
        if (!f.exists()) { cache.remove(s); return null }
        cache[s]?.let { (stamp, bmp) -> if (stamp == f.lastModified()) return bmp }
        val bmp = runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull() ?: return null
        cache[s] = f.lastModified() to bmp
        return bmp
    }

    /** The portrait used when there is no custom backdrop (the user's own portrait, or the built-in one). */
    fun portrait(c: Context, s: Screen): Bitmap? =
        PortraitStore.load(c, s.persona) ?: runCatching {
            BitmapFactory.decodeResource(
                c.resources,
                if (s.persona == PortraitOwner.CORTANA) com.masterchief.v2.R.drawable.portrait_cortana else com.masterchief.v2.R.drawable.portrait_chief
            )
        }.getOrNull()

    suspend fun fromGallery(c: Context, s: Screen, uri: Uri) = withContext(Dispatchers.IO) {
        val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(c.contentResolver, uri)) { d, info, _ ->
            val longest = maxOf(info.size.width, info.size.height)
            if (longest > 2000) { val k = 2000f / longest; d.setTargetSize((info.size.width * k).toInt(), (info.size.height * k).toInt()) }
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        save(c, s, bmp)
    }

    private fun save(c: Context, s: Screen, src: Bitmap) {
        val bmp = if (src.width.toFloat() / src.height > 0.7f) tall(src) else src
        file(c, s).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        cache.remove(s)
        _version.value++
    }

    /**
     * A square or wide picture on a tall phone screen: keep the whole picture across the width, centred, on its own
     * background colour, with the top and bottom edges faded so there are no hard lines.
     */
    private fun tall(src: Bitmap): Bitmap {
        val w = src.width
        val h = (w * 2.17f).toInt()
        val fill = edgeColour(src)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = android.graphics.Canvas(out)
        cv.drawColor(fill)
        val top = ((h - src.height) / 2f)
        cv.drawBitmap(src, 0f, top, null)
        val fade = src.height * 0.14f
        val clear = fill and 0x00FFFFFF
        val p = android.graphics.Paint()
        p.shader = android.graphics.LinearGradient(0f, top, 0f, top + fade, fill, clear, android.graphics.Shader.TileMode.CLAMP)
        cv.drawRect(0f, top, w.toFloat(), top + fade, p)
        val bottom = top + src.height
        p.shader = android.graphics.LinearGradient(0f, bottom - fade, 0f, bottom, clear, fill, android.graphics.Shader.TileMode.CLAMP)
        cv.drawRect(0f, bottom - fade, w.toFloat(), bottom, p)
        return out
    }

    /** The average colour along the picture's top and bottom rows. */
    private fun edgeColour(b: Bitmap): Int {
        var r = 0L; var g = 0L; var bl = 0L; var n = 0
        val step = (b.width / 40).coerceAtLeast(1)
        for (y in listOf(1, b.height - 2)) for (x in 0 until b.width step step) {
            val c = b.getPixel(x, y.coerceIn(0, b.height - 1))
            r += (c shr 16) and 0xFF; g += (c shr 8) and 0xFF; bl += c and 0xFF; n++
        }
        return android.graphics.Color.rgb((r / n).toInt(), (g / n).toInt(), (bl / n).toInt())
    }

    fun reset(c: Context, s: Screen) { file(c, s).delete(); cache.remove(s); _version.value++ }

    /** One picture from the gallery on every screen. */
    suspend fun fromGalleryForAll(c: Context, uri: Uri) {
        fromGallery(c, Screen.COMMAND, uri)
        withContext(Dispatchers.IO) { copyToAll(c, Screen.COMMAND) }
    }

    /** Uses one screen's backdrop on every screen. */
    fun copyToAll(c: Context, from: Screen) {
        val src = file(c, from).takeIf { it.exists() } ?: return
        Screen.entries.filter { it != from }.forEach { src.copyTo(file(c, it), overwrite = true); cache.remove(it) }
        _version.value++
    }

    /** Generates an original tall backdrop for [s] with the user's Gemini or OpenRouter key. */
    suspend fun generate(c: Context, s: Screen, extra: String = "") {
        val set = SpartanApp.instance.settings.current()
        val provider = ImageGen.available(set) ?: throw AiException("Add a Gemini or OpenRouter key first (Systems → AI & memory → AI Providers)")
        val prompt = "Cinematic vertical phone wallpaper, 9:16 portrait orientation: ${s.prompt}" +
            (if (extra.isNotBlank()) ". $extra" else "") +
            ". Moody dark blue and teal palette, lots of dark negative space so text panels can sit on top, volumetric light, " +
            "ultra detailed, 8k. Entirely original design: no text, no logos, no watermarks, no existing game or film characters."
        val models = if (provider == Provider.GEMINI) geminiImageModels(set.geminiKey) else listOf(ImageGen.OPENROUTER_MODEL)
        var last: Exception? = null
        for (m in models) {
            try {
                val bytes = ImageGen.generate(set, provider, m, prompt, aspect = "9:16")
                val bmp = withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
                    ?: throw AiException("The image could not be read")
                withContext(Dispatchers.IO) { save(c, s, bmp) }
                return
            } catch (e: Exception) { last = e }
        }
        throw last ?: AiException("No image model available")
    }

    /** The default image model first, then any other Gemini image model the key has (newest first). */
    private suspend fun geminiImageModels(key: String): List<String> {
        val found = runCatching {
            Http.get("https://generativelanguage.googleapis.com/v1beta/models?pageSize=1000", mapOf("x-goog-api-key" to key))
                .jsonObject["models"]!!.jsonArray.mapNotNull { m ->
                    val o = m.jsonObject
                    val name = (o["name"] as? JsonPrimitive)?.contentOrNull?.removePrefix("models/") ?: return@mapNotNull null
                    val methods = o["supportedGenerationMethods"]?.jsonArray?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
                    name.takeIf { it.startsWith("gemini") && it.contains("image") && "generateContent" in methods }
                }
        }.getOrDefault(emptyList())
        fun ver(n: String) = Regex("gemini-(\\d+(?:\\.\\d+)?)").find(n)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
        return (listOf(ImageGen.GEMINI_MODEL) + found.sortedByDescending { ver(it) }).distinct().take(4)
    }
}
