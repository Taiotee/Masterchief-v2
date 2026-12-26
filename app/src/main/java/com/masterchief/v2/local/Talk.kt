package com.masterchief.v2.local

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.masterchief.v2.voice.WakeWord.ModelState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Conversation without the internet: Liquid's LFM2.5 1.2B, run on this phone. It only talks. It is given no tools, so
 * nothing it says can touch the phone, and [TalkRules] keeps orders and live questions away from it. It takes nearly a
 * gigabyte of memory while in use, so it is opened when needed and closed after a few quiet minutes.
 */
internal object Talk {
    private const val FILE = "talk-1.gguf"
    const val MB = 696
    private const val SIZE = 695_755_488L
    private const val SHA = "bb741ebb106d543e9de114b843a3d3d73d51c74b5801e69da2abde821a0cb3e1"
    private const val URL = "https://huggingface.co/LiquidAI/LFM2.5-1.2B-Instruct-GGUF/resolve/8ed288026e23958ad9dfa92d53ed773a8eee7125/LFM2.5-1.2B-Instruct-QAD-Q4_0.gguf"
    private const val NEEDS_FREE = 1_100_000_000L
    private const val QUIET_MS = 4 * 60_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<ModelState?>(null)
    fun state(c: Context): StateFlow<ModelState?> {
        if (_state.value == null) _state.value = if (file(c).length() == SIZE) ModelState.Ready else ModelState.Missing
        return _state
    }
    private fun dir(c: Context) = File(c.filesDir, "talk").apply { mkdirs() }
    private fun file(c: Context) = File(dir(c), FILE)
    private fun part(c: Context) = File(dir(c), "$FILE.part")
    private fun prefs(c: Context) = c.getSharedPreferences("offline_talk", 0)
    fun ready(c: Context) = state(c).value == ModelState.Ready
    fun supported() = TalkNet.supported()
    /** MB already fetched by a download that didn't finish. */
    fun fetchedMb(c: Context) = (part(c).length() / 1_000_000).toInt()

    fun onMobileData(c: Context): Boolean = c.getSystemService(ConnectivityManager::class.java).let { m ->
        m.getNetworkCapabilities(m.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == false
    }

    // ---------------------------------------------------------------- fetching it

    private var job: Job? = null
    @Synchronized fun start(context: Context) {
        val c = context.applicationContext
        if (job?.isActive == true || ready(c)) return
        _state.value = ModelState.Downloading(part(c).length().toFloat() / SIZE)
        job = scope.launch {
            _state.value = try { download(c) } catch (e: CancellationException) { ModelState.Missing } catch (e: Exception) {
                ModelState.Failed(if (e is IOException) "The connection dropped at ${fetchedMb(c)} of $MB MB. Tap Continue to carry on from there." else "Download failed: ${e.message}")
            }
        }
    }
    fun pause() { job?.cancel() }

    /** Carries on where an earlier try stopped, and a few times by itself when the connection drops. */
    private suspend fun download(c: Context): ModelState {
        val part = part(c)
        if (dir(c).usableSpace < SIZE - part.length() + 300_000_000L) return ModelState.Failed("Not enough storage: this needs about 1 GB free.")
        var tries = 0
        while (part.length() < SIZE) {
            val had = part.length()
            try { fetch(part) } catch (e: IOException) {
                tries = if (part.length() - had > 2_000_000L) 1 else tries + 1
                if (tries > 5) throw e
                delay(3_000L * tries)
            }
        }
        val sum = MessageDigest.getInstance("SHA-256")
        part.inputStream().use { i -> val b = ByteArray(1 shl 18); while (true) { val n = i.read(b); if (n < 0) break; sum.update(b, 0, n) } }
        if (part.length() != SIZE || sum.digest().joinToString("") { "%02x".format(it) } != SHA) {
            part.delete()
            return ModelState.Failed("The download came through damaged, so I removed it. Try again.")
        }
        if (!part.renameTo(file(c))) return ModelState.Failed("I couldn't save it on this phone.")
        return ModelState.Ready
    }

    private suspend fun fetch(part: File) = withContext(Dispatchers.IO) {
        val client = com.masterchief.v2.ai.Http.client.newBuilder().readTimeout(40, TimeUnit.SECONDS).callTimeout(0, TimeUnit.SECONDS).build()
        val from = part.length()
        client.newCall(Request.Builder().url(URL).apply { if (from > 0) header("Range", "bytes=$from-") }.build()).execute().use { r ->
            if (r.code == 416) { part.delete(); return@use }
            if (!r.isSuccessful) throw if (r.code >= 500 || r.code == 429) IOException("server busy") else IllegalStateException("the server answered ${r.code}")
            val on = r.code == 206
            var got = if (on) from else 0L
            val input = r.body?.byteStream() ?: throw IOException("empty answer")
            FileOutputStream(part, on).use { out ->
                val b = ByteArray(64 * 1024)
                while (true) {
                    if (!isActive) throw CancellationException("paused")
                    val n = input.read(b); if (n < 0) break
                    out.write(b, 0, n); got += n
                    if (got > SIZE) { out.close(); part.delete(); throw IllegalStateException("that wasn't the right file") }
                    _state.value = ModelState.Downloading((got.toFloat() / SIZE).coerceAtMost(0.999f))
                }
            }
        }
    }

    suspend fun remove(c: Context) { pause(); lock.withLock { closeNow() }; file(c).delete(); part(c).delete(); _state.value = ModelState.Missing }

    // ---------------------------------------------------------------- talking

    private val lock = Mutex()
    private var handle = 0L
    private var closer: Job? = null

    /** [ok] = it came from the model (or was worked out); otherwise [text] says why there's no answer. */
    data class Said(val text: String, val ok: Boolean, val speed: String = "")

    /** What it answers to [said], or null when it isn't installed or can't be used on this phone. */
    suspend fun ask(c: Context, chief: Boolean, before: List<Pair<Boolean, String>>, said: String, tuneFirst: Boolean = false): Said? {
        if (!ready(c) || !supported()) return null
        TalkRules.instead(said)?.let { return Said(it, true, "no AI needed") }
        return lock.withLock {
            closer?.cancel()
            try {
                if (handle == 0L) {
                    if (free(c) < NEEDS_FREE) return Said("My offline AI needs about 1 GB of free memory, and your phone doesn't have that right now. Close some apps and ask again.", false)
                    handle = withContext(Dispatchers.IO) { if (TalkNet.loaded) TalkNet.open(file(c).path.toByteArray(), TalkRules.ROOM, threads(c)) else 0L }
                    if (handle == 0L) return Said("My offline AI didn't start. Remove it and download it again in Systems → AI & memory → On this phone.", false)
                }
                if (tuneFirst) tune(c)
                val raw = run(TalkRules.instructions(chief), TalkRules.chat(before, said), TalkRules.MOST) ?: return Said("I couldn't come up with an answer to that.", false)
                val s = TalkNet.stats(handle)
                Said(TalkRules.answer(said, raw) ?: "I don't have an answer to that.", true, "started after %.1f s, wrote %.1f words a second".format(java.util.Locale.US, s[1] / 1000, s[2] * 0.75 / (s[3] / 1000).coerceAtLeast(0.001)))
            } finally {
                closer = scope.launch { delay(QUIET_MS); lock.withLock { closeNow() } }
            }
        }
    }

    private fun closeNow() { if (handle != 0L) { TalkNet.close(handle); handle = 0L } }

    /** Runs the engine. When the caller is stopped, so is the engine, within a moment. */
    private suspend fun run(instructions: String, chat: String, most: Int): String? = coroutineScope {
        val h = handle
        TalkNet.stop(h, false)
        val work = async(Dispatchers.Default) { TalkNet.ask(h, instructions.toByteArray(), chat.toByteArray(), most)?.toString(Charsets.UTF_8) }
        try { work.await() } catch (e: CancellationException) { TalkNet.stop(h, true); throw e }
    }

    fun tuned(c: Context) = prefs(c).getInt("threads", 0) > 0

    /** Measures once which number of cores answers fastest on this phone, with a short answer each. */
    private suspend fun tune(c: Context) {
        if (tuned(c) || handle == 0L) return
        val times = listOf(2, 3, 4).associateWith { n ->
            TalkNet.threads(handle, n)
            run(TalkRules.instructions(false), TalkRules.chat(emptyList(), "Tell me about the sea."), 16)
            TalkNet.stats(handle).let { it[1] + it[3] * 3 }     // a usual answer is longer than this one
        }
        val best = times.filterValues { it > 0 }.minByOrNull { it.value }?.key ?: return
        prefs(c).edit().putInt("threads", best).apply()
        TalkNet.threads(handle, best)
    }

    private fun free(c: Context) = ActivityManager.MemoryInfo().also { c.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.availMem

    /** How many processor cores to use: what [tune] measured, or else the fast ones. */
    private fun threads(c: Context): Int = prefs(c).getInt("threads", 0).takeIf { it > 0 } ?: runCatching {
        val top = (0 until Runtime.getRuntime().availableProcessors()).map { File("/sys/devices/system/cpu/cpu$it/cpufreq/cpuinfo_max_freq").readText().trim().toLong() }
        top.count { it >= top.max() * 0.9 }
    }.getOrDefault(2).coerceIn(2, 4)
}
