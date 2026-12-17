package com.masterchief.v2.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Finds a server's address. The phone's own lookup first; if that fails for a name (it happened for Google's
 * Gemini server on the user's phone while the internet worked), ask Google's and then Cloudflare's lookup
 * services directly over HTTPS.
 */
internal object SafeDns : okhttp3.Dns {
    private val boot = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build()
    private fun service(url: String, vararg ips: String) = okhttp3.dnsoverhttps.DnsOverHttps.Builder()
        .client(boot)
        .url(url.toHttpUrl())
        .bootstrapDnsHosts(ips.map { java.net.InetAddress.getByName(it) })
        .includeIPv6(false)
        .build()
    private val google by lazy { service("https://dns.google/dns-query", "8.8.8.8", "8.8.4.4") }
    private val cloudflare by lazy { service("https://cloudflare-dns.com/dns-query", "1.1.1.1", "1.0.0.1") }
    private val remembered = java.util.concurrent.ConcurrentHashMap<String, Pair<List<java.net.InetAddress>, Long>>()

    override fun lookup(hostname: String): List<java.net.InetAddress> {
        try {
            return okhttp3.Dns.SYSTEM.lookup(hostname)
        } catch (e: java.net.UnknownHostException) {
            remembered[hostname]?.let { (a, t) -> if (System.currentTimeMillis() - t < 30 * 60_000L) return a }
            for (s in listOf(google, cloudflare)) {
                val a = runCatching { s.lookup(hostname) }.getOrNull()
                if (!a.isNullOrEmpty()) { remembered[hostname] = a to System.currentTimeMillis(); return a }
            }
            throw e
        }
    }
}

internal object Http {
    val json = Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false }

    val client: OkHttpClient = OkHttpClient.Builder()
        .dns(SafeDns)
        .addInterceptor(ApiSwitch.interceptor)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()

    suspend fun get(url: String, headers: Map<String, String> = emptyMap()): JsonElement =
        execute(Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.get().build())

    suspend fun post(url: String, body: JsonElement, headers: Map<String, String> = emptyMap()): JsonElement =
        execute(
            Request.Builder().url(url)
                .apply { headers.forEach { (k, v) -> header(k, v) } }
                .post(json.encodeToString(JsonElement.serializer(), body).toRequestBody(JSON_TYPE))
                .build()
        )

    /** Plain text (RSS feeds, pages). */
    suspend fun text(url: String, headers: Map<String, String> = emptyMap()): String = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0 (Android) SpartanOS")
            .apply { headers.forEach { (k, v) -> header(k, v) } }.get().build()
        val response = try { client.newCall(request).execute() } catch (e: ApiSwitch.Off) {
            throw AiException(e.message!!)
        } catch (e: IOException) {
            throw AiException("Can't reach ${request.url.host}: ${e.message ?: "network error"}")
        }
        response.use {
            if (!it.isSuccessful) throw AiException("${request.url.host} returned ${it.code}")
            it.body?.string().orEmpty()
        }
    }

    private suspend fun execute(request: Request): JsonElement = withContext(Dispatchers.IO) {
        val response = try {
            client.newCall(request).execute()
        } catch (e: ApiSwitch.Off) {
            throw AiException(e.message!!)
        } catch (e: IOException) {
            throw AiException("Can't reach ${request.url.host}: ${e.message ?: "network error"}")
        }
        response.use {
            val text = it.body?.string().orEmpty()
            if (!it.isSuccessful) throw AiException("${request.url.host} returned ${it.code}: ${errorMessage(text)}")
            try {
                json.parseToJsonElement(text)
            } catch (e: Exception) {
                throw AiException("${request.url.host} sent an unreadable reply")
            }
        }
    }

    private fun errorMessage(body: String): String = try {
        val obj = json.parseToJsonElement(body).jsonObject
        val err = obj["error"]
        when (err) {
            is JsonObject -> err["message"]?.jsonPrimitive?.contentOrNull ?: body.take(200)
            null -> body.take(200)
            else -> err.jsonPrimitive.contentOrNull ?: body.take(200)
        }
    } catch (e: Exception) {
        body.take(200).ifBlank { "no details" }
    }
}
