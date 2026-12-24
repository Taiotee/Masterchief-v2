package com.masterchief.v2.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.ai.ApiSwitch
import com.masterchief.v2.ai.Http
import com.masterchief.v2.net.NetRules.Level
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * Measures the internet connection to the servers Spartan really uses. The quick check is a few empty requests to
 * Google (a few KB); the full test also sends and fetches a little data (about 150 KB). Nothing personal and no key is sent.
 */
internal object NetHealth {
    data class Reading(val level: Level = Level.UNKNOWN, val delay: Int? = null, val up: Int? = null, val down: Int? = null, val at: Long = 0, val speedAt: Long = 0, val via: String = "") {
        val age get() = System.currentTimeMillis() - at
    }

    private val _now = MutableStateFlow(Reading())
    val now: StateFlow<Reading> = _now
    private val lock = Mutex()
    /** When a live conversation last fell behind: quick answers don't prove it would keep up now. */
    @Volatile private var behindAt = 0L

    private const val GEMINI = "https://generativelanguage.googleapis.com/generate_204"
    private const val PLAIN = "https://www.gstatic.com/generate_204"
    private const val LIST = "https://openrouter.ai/api/v1/models"

    private val client by lazy { Http.client.newBuilder().connectTimeout(5, TimeUnit.SECONDS).callTimeout(5, TimeUnit.SECONDS).build() }
    private val slow by lazy { client.newBuilder().callTimeout(12, TimeUnit.SECONDS).build() }

    private fun caps(c: Context) = runCatching { c.getSystemService(ConnectivityManager::class.java).let { it.getNetworkCapabilities(it.activeNetwork) } }.getOrNull()
    fun online(c: Context = SpartanApp.instance) = caps(c)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    fun via(c: Context = SpartanApp.instance): String = caps(c).let {
        when {
            it == null -> "not connected"
            it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"
            else -> "connected"
        }
    }

    private fun host() = if (ApiSwitch.on(ApiSwitch.Api.GEMINI)) GEMINI else PLAIN

    /** ms for an empty request, or null when no answer came. */
    private suspend fun ping(): Int? = timed { client.newCall(Request.Builder().url(host()).build()).execute().close() }

    private suspend fun timed(block: () -> Unit): Int? = runInterruptible(Dispatchers.IO) {
        val t = System.nanoTime()
        try { block(); ((System.nanoTime() - t) / 1_000_000).toInt() } catch (e: java.io.InterruptedIOException) {
            if (Thread.interrupted()) throw InterruptedException()
            null
        } catch (e: java.io.IOException) { null }
    }

    /** The first request also sets the connection up, so only the ones after it say how fast answers come. */
    private suspend fun pings(): Triple<Int?, Int, Int> {
        val first = ping()
        val rest = listOf(ping(), ping())
        val good = rest.filterNotNull()
        return Triple(good.minOrNull() ?: first, (rest + first).count { it == null }, 3)
    }

    /** A light check, unless one was done in the last [maxAge] ms. */
    suspend fun quick(maxAge: Long = 45_000): Reading = lock.withLock {
        val old = _now.value
        if (old.level != Level.UNKNOWN && old.age < maxAge) return old
        val r = if (!online()) Reading(Level.NONE, at = System.currentTimeMillis())
        else {
            val p = withTimeoutOrNull(9_000) { pings() } ?: Triple(null, 3, 3)
            // the speeds of a recent full test on the same connection still count: quick answers say nothing about them
            val t = System.currentTimeMillis()
            val v = via()
            val keep = old.via == v && t - old.speedAt < 5 * 60_000L
            val up = old.up.takeIf { keep }
            val down = old.down.takeIf { keep }
            val l = NetRules.level(true, p.first, p.second, p.third, up, down)
            Reading(if (t - behindAt < 2 * 60_000L && l < Level.WEAK) Level.WEAK else l, p.first, up, down, t, if (keep) old.speedAt else 0, v)
        }
        _now.value = r
        r
    }

    /** The full test: how quickly Google answers, and how fast this phone really sends and receives. */
    suspend fun test(onStep: (String) -> Unit = {}): Reading = lock.withLock {
        if (!online()) return Reading(Level.NONE, at = System.currentTimeMillis()).also { _now.value = it }
        onStep("Checking how quickly Google answers…")
        val (delay, lost, tries) = withTimeoutOrNull(12_000) { pings() } ?: Triple(null, 3, 3)
        var up: Int? = null
        var down: Int? = null
        if (delay != null) {
            onStep("Checking how fast your phone sends…")
            val size = 48_000
            val data = ByteArray(size).also { java.util.Random().nextBytes(it) }
            val t = timed { slow.newCall(Request.Builder().url(host()).post(data.toRequestBody()).build()).execute().close() }
            up = kbps(size, (t ?: 12_000) - if (t == null) 0 else delay)
            if (ApiSwitch.on(ApiSwitch.Api.OPENROUTER)) {
                onStep("Checking how fast it receives…")
                var got = 0
                val from = System.nanoTime()
                timed {
                    slow.newCall(Request.Builder().url(LIST).header("Accept-Encoding", "gzip").build()).execute().use { r ->
                        val s = r.body?.byteStream() ?: return@use
                        val b = ByteArray(8192)
                        while (got < 400_000) { val n = s.read(b); if (n < 0) break; got += n }
                    }
                }
                val ms = ((System.nanoTime() - from) / 1_000_000).toInt()
                if (got > 20_000 || ms > 10_000) down = kbps(got, ms - delay)
            }
        }
        behindAt = 0
        val t = System.currentTimeMillis()
        Reading(NetRules.level(true, delay, lost, tries, up, down), delay, up, down, t, t, via()).also { _now.value = it }
    }

    private fun kbps(bytes: Int, ms: Int) = (bytes * 8L / maxOf(ms, 20)).toInt()

    /** Live conversation noticed the connection isn't keeping up. */
    fun fellBehind() { behindAt = System.currentTimeMillis(); _now.value = _now.value.copy(level = Level.WEAK, at = behindAt) }

    /** The result in plain words. */
    fun report(r: Reading): String {
        val facts = listOfNotNull(
            r.delay?.let { "answers in $it ms" },
            r.up?.let { "sends ${NetRules.speed(it)}" },
            r.down?.let { "receives ${NetRules.speed(it)}" },
        )
        return "Internet: ${r.level.label.lowercase()}, on ${via()}" + (if (facts.isEmpty()) "" else " (${facts.joinToString(", ")})") + ". " + NetRules.meaning(r.level)
    }

    /** After something failed: whether the connection is to blame, or "". */
    suspend fun blame(): String = NetRules.blame((withTimeoutOrNull(6_000) { quick(10_000) } ?: Reading(if (online()) Level.WEAK else Level.NONE)).level)
}

/** Keeps little data waiting inside the phone, so Spartan can tell at once when a live conversation falls behind. */
internal object SmallSendBuffer : javax.net.SocketFactory() {
    private val d: javax.net.SocketFactory = javax.net.SocketFactory.getDefault()
    private fun java.net.Socket.small() = apply { runCatching { sendBufferSize = 32 * 1024 } }
    override fun createSocket(): java.net.Socket = d.createSocket().small()
    override fun createSocket(host: String?, port: Int): java.net.Socket = d.createSocket(host, port).small()
    override fun createSocket(host: String?, port: Int, local: java.net.InetAddress?, localPort: Int): java.net.Socket = d.createSocket(host, port, local, localPort).small()
    override fun createSocket(host: java.net.InetAddress?, port: Int): java.net.Socket = d.createSocket(host, port).small()
    override fun createSocket(host: java.net.InetAddress?, port: Int, local: java.net.InetAddress?, localPort: Int): java.net.Socket = d.createSocket(host, port, local, localPort).small()
}
