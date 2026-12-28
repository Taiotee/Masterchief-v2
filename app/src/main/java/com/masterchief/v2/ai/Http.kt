package com.masterchief.v2.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.encodeToStream
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dispatcher
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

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
        .dispatcher(Dispatcher().apply { maxRequests = 64; maxRequestsPerHost = 32 })
        .addInterceptor(ApiSwitch.interceptor)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()

    suspend fun get(url: String, headers: Map<String, String> = emptyMap()): JsonElement =
        execute(Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.get().build())

    /** [step]: the AI's next move in a job, which a spoken order only waits so long for ([JobControl]). */
    suspend fun post(url: String, body: JsonElement, headers: Map<String, String> = emptyMap(), step: Boolean = false): JsonElement =
        execute(
            Request.Builder().url(url)
                .apply { headers.forEach { (k, v) -> header(k, v) } }
                .post(json.encodeToString(JsonElement.serializer(), body).toRequestBody(JSON_TYPE))
                .build(), step
        )

    /** Like [post], for a request with files in it: written out as it is sent, never held in memory a second and third time. */
    suspend fun postFiles(url: String, body: JsonElement, headers: Map<String, String> = emptyMap()): JsonElement {
        val stream = object : okhttp3.RequestBody() {
            private val size by lazy { Count().also { write(it) }.n }
            override fun contentType() = JSON_TYPE
            override fun contentLength() = size
            override fun writeTo(sink: okio.BufferedSink) { sink.outputStream().let { write(it); it.flush() } }
            @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
            private fun write(o: java.io.OutputStream) = with(json) { encodeToStream(JsonElement.serializer(), body, o) }
        }
        return execute(Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.post(stream).build())
    }

    private class Count : java.io.OutputStream() {
        var n = 0L
        override fun write(b: Int) { n++ }
        override fun write(b: ByteArray, off: Int, len: Int) { n += len }
    }

    /** Plain text (RSS feeds, pages). */
    suspend fun text(url: String, headers: Map<String, String> = emptyMap()): String {
        val request = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0 (Android) SpartanOS")
            .apply { headers.forEach { (k, v) -> header(k, v) } }.get().build()
        val (code, body) = JobControl.guard(false, request.url.host) { fetch(request) }
        if (code !in 200..299) throw AiException("${request.url.host} returned $code")
        return body
    }

    /** Status and body. Cancelling (Stop, or taking too long) ends the request itself. */
    private suspend fun fetch(request: Request): Pair<Int, String> = suspendCancellableCoroutine { cont ->
        val call = client.newCall(request)
        cont.invokeOnCancellation { runCatching { call.cancel() } }
        fun fail(e: Throwable) {
            if (cont.isActive) cont.resumeWithException(
                if (e is ApiSwitch.Off) AiException(e.message!!) else NoConnection("Can't reach ${request.url.host}: ${e.message ?: "network error"}")
            )
        }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = fail(e)
            override fun onResponse(call: Call, response: Response) {
                val r = runCatching { response.use { it.code to it.body?.string().orEmpty() } }
                r.onSuccess { if (cont.isActive) cont.resume(it) }.onFailure { fail(it) }
            }
        })
    }

    private suspend fun execute(request: Request, step: Boolean = false): JsonElement {
        val (code, text) = JobControl.guard(step, request.url.host) { fetch(request) }
        return withContext(Dispatchers.IO) {
            if (code !in 200..299) throw AiException("${request.url.host} returned $code: ${errorMessage(text)}")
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
