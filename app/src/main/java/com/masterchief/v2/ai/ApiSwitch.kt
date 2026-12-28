package com.masterchief.v2.ai

import android.content.Context
import com.masterchief.v2.SpartanApp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.IOException

/**
 * On/off switches for each outside service Spartan connects to (Systems → AI & memory → Connections).
 * A switched-off service is never contacted: every request to its hosts is stopped on the phone
 * before anything leaves it.
 */
object ApiSwitch {
    enum class Api(val label: String, val what: String, val hosts: List<String>) {
        OPENROUTER("OpenRouter", "AI models through your OpenRouter key", listOf("openrouter.ai")),
        GEMINI(
            "Google Gemini", "Gemini models, live conversation, natural voices, transcription and image making",
            listOf("generativelanguage.googleapis.com")
        ),
        LOCAL("Local AI server", "Ollama / LM Studio on your Wi-Fi", emptyList()),
        WEB(
            "Web search & browsing", "Online answers: searching the web and reading pages (DuckDuckGo, Bing, Google News, Wikipedia, any site you ask about)",
            listOf("duckduckgo.com", "wikipedia.org", "news.google.com", "www.bing.com")
        ),
        EMAIL("Email", "Reading and sending mail through your linked mailboxes", emptyList()),
        PRICES("Crypto prices", "CoinGecko and Binance market prices and charts", listOf("api.coingecko.com", "api.binance.com")),
        NEWS("Crypto news", "CoinDesk, Cointelegraph and Decrypt news feeds", listOf("coindesk.com", "cointelegraph.com", "decrypt.co")),
        SOLANA("Solana network", "Reading your watched wallet's balance (never sends)", listOf("api.mainnet-beta.solana.com")),
        WEATHER("Weather", "Open-Meteo forecasts", listOf("open-meteo.com")),
        PARKING_MAP("Parking map", "OpenStreetMap: which car park you're in and its rules (gets the spot, nothing about you)", listOf("overpass-api.de")),
        GITHUB("GitHub (updates & skills)", "Checking for and downloading Spartan updates, brain and skills", listOf("github.com", "githubusercontent.com")),
        VOICE_MODELS("Offline voice model download", "One-time download of the wake-word / voice-print models", listOf("alphacephei.com")),
    }

    class Off(val api: Api) : IOException("${api.label} is switched off (Systems → AI & memory → Connections)")

    private const val PREFS = "api_switches"
    private val _state = MutableStateFlow<Map<Api, Boolean>>(emptyMap())
    val state: StateFlow<Map<Api, Boolean>> get() { load(); return _state }

    private fun ctx(): Context? = runCatching { SpartanApp.instance }.getOrNull()

    private fun load() {
        if (_state.value.isNotEmpty()) return
        val p = ctx()?.getSharedPreferences(PREFS, 0) ?: return
        _state.value = Api.entries.associateWith { p.getBoolean(it.name, true) }
    }

    fun on(api: Api): Boolean { load(); return _state.value[api] ?: true }

    fun set(api: Api, on: Boolean) {
        load()
        ctx()?.getSharedPreferences(PREFS, 0)?.edit()?.putBoolean(api.name, on)?.apply()
        _state.value = _state.value + (api to on)
    }

    fun forProvider(p: Provider): Api = when (p) {
        Provider.OPENROUTER -> Api.OPENROUTER
        Provider.GEMINI -> Api.GEMINI
        Provider.LOCAL -> Api.LOCAL
    }

    /** Throws [Off] when [api] is switched off. */
    fun require(api: Api) { if (!on(api)) throw Off(api) }

    /** The switched-off service a host belongs to, if any. */
    fun blocking(host: String): Api? {
        val h = host.lowercase()
        return Api.entries.firstOrNull { a -> a.hosts.any { h == it || h.endsWith(".$it") } && !on(a) }
    }

    /** OkHttp guard: stops any request to a switched-off service. */
    val interceptor = okhttp3.Interceptor { chain ->
        blocking(chain.request().url.host)?.let { throw Off(it) }
        chain.proceed(chain.request())
    }
}
