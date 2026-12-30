package com.masterchief.v2.web

import android.content.Context
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.ai.AiException
import com.masterchief.v2.ai.ApiSwitch
import com.masterchief.v2.ai.ChatMessage
import com.masterchief.v2.ai.Http
import com.masterchief.v2.ai.Role
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class Source(val title: String, val url: String)
data class Hit(val title: String, val url: String, val snippet: String)
data class Answer(val text: String, val sources: List<Source>, val via: String)

/** A file the user attached to a question (copied into Spartan's cache). */
data class Attachment(val name: String, val mime: String, val file: java.io.File)

/** One earlier exchange, so follow-up questions keep their context. */
data class Turn(val question: String, val answer: String)

/**
 * Online answers. With a Gemini key: Gemini answers with live Google Search results (grounding).
 * Without one: Spartan searches the web itself (DuckDuckGo, Wikipedia), reads the top pages and your
 * own AI model writes the answer from them. Either way the sources come back with the answer.
 */
object Web {
    private const val GEM = "https://generativelanguage.googleapis.com/v1beta"
    private const val UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36"

    private fun today() = SimpleDateFormat("EEEE d MMMM yyyy, HH:mm", Locale.getDefault()).format(Date())
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    fun requireOn() {
        if (!ApiSwitch.on(ApiSwitch.Api.WEB)) throw AiException("Web search is switched off (Systems → AI & memory → Connections)")
    }

    // ---------------------------------------------------------------- answers

    /** A full, sourced answer to [question], following on from [history]. */
    suspend fun ask(
        c: Context, question: String, history: List<Turn> = emptyList(), brief: Boolean = false,
        files: List<Attachment> = emptyList(),
    ): Answer {
        requireOn()
        val key = runCatching { SpartanApp.instance.settings.current().geminiKey }.getOrDefault("")
        var why: String? = null
        if (key.isNotBlank() && ApiSwitch.on(ApiSwitch.Api.GEMINI)) {
            val all = models(c, key)
            val ready = all.filter { !resting(c, it) }.take(3)
            why = if (all.isEmpty()) "no Gemini model found for your key" else "its free search allowance is used up for now"
            // each model has its own allowance: when one is used up, the next may still have some
            for (m in ready) {
                try { return grounded(c, key, m, question, history, brief, files) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: com.masterchief.v2.ai.StoppedByUser) { throw e }
                catch (e: Exception) {
                    if (WebRules.usedUp(e.message)) { rest(c, m); continue }
                    why = e.message
                    if (e.message?.contains("returned 404") != true) break
                }
            }
        }
        return try {
            researched(c, question, history, brief, files)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e
        } catch (e: com.masterchief.v2.ai.StoppedByUser) { throw e
        } catch (e: Exception) {
            throw AiException(listOfNotNull(why?.let { "Gemini search: $it" }, e.message).joinToString(" · "))
        }
    }

    /** An answer from Google Search itself, written the way [system] says. Null: no key, switched off, or the allowance is used up. */
    suspend fun google(c: Context, question: String, system: String): Answer? {
        requireOn()
        val key = runCatching { SpartanApp.instance.settings.current().geminiKey }.getOrDefault("")
        if (key.isBlank() || !ApiSwitch.on(ApiSwitch.Api.GEMINI)) return null
        for (m in models(c, key).filter { !resting(c, it) }.take(3)) {
            try { return grounded(c, key, m, question, emptyList(), false, emptyList(), system) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: com.masterchief.v2.ai.StoppedByUser) { throw e }
            catch (e: Exception) { if (WebRules.usedUp(e.message)) rest(c, m) }
        }
        return null
    }

    private fun systemText(brief: Boolean) = """
        You are the web intelligence of Spartan OS, answering with live information from the internet.
        It is now ${today()}. Use up-to-date search results, not memory, for anything that can change
        (news, prices, scores, releases, people, laws, schedules). Give a rich, complete, well-organised answer:
        lead with the direct answer, then the key details, numbers and dates. Use short headings or bullet points
        when they help, and plain language. Say clearly when sources disagree or something is uncertain or unconfirmed.
        ${if (brief) "Keep it compact: the essentials in a short paragraph or a few bullets." else ""}
        Never invent facts, figures, quotes or links.
    """.trimIndent()

    /** Gemini + Google Search grounding. */
    private suspend fun grounded(c: Context, key: String, m: String, question: String, history: List<Turn>, brief: Boolean, files: List<Attachment>, system: String = systemText(brief)): Answer {
        // everything that goes along has to fit in one request, and in the phone's memory
        var room = MOST_ALONG
        val fileParts = files.flatMap { a ->
            val part = filePart(c, a, room)
            if (part.containsKey("inlineData")) room -= minOf(a.file.length(), room)
            listOfNotNull(part, figures(c, a))
        }
        val body = buildJsonObject {
            put("systemInstruction", buildJsonObject { put("parts", buildJsonArray { add(buildJsonObject { put("text", system) }) }) })
            put("contents", buildJsonArray {
                history.takeLast(6).forEach { t ->
                    add(turn("user", t.question)); add(turn("model", t.answer.take(4000)))
                }
                add(buildJsonObject {
                    put("role", "user")
                    put("parts", buildJsonArray {
                        fileParts.forEach { add(it) }
                        add(buildJsonObject { put("text", question) })
                    })
                })
            })
            put("tools", buildJsonArray { add(buildJsonObject { put("google_search", buildJsonObject { }) }) })
        }
        val url = "$GEM/models/$m:generateContent"; val auth = mapOf("x-goog-api-key" to key)
        val r = (if (files.isEmpty()) Http.post(url, body, auth) else Http.postFiles(url, body, auth)).jsonObject
        val cand = (r["candidates"] as? JsonArray)?.firstOrNull()?.jsonObject ?: throw AiException("Gemini gave no answer")
        val text = (cand["content"] as? JsonObject)?.get("parts")?.jsonArray
            ?.mapNotNull { (it.jsonObject["text"] as? JsonPrimitive)?.contentOrNull }?.joinToString("")?.trim().orEmpty()
        if (text.isBlank()) throw AiException("Gemini gave an empty answer")
        val sources = ((cand["groundingMetadata"] as? JsonObject)?.get("groundingChunks") as? JsonArray).orEmpty().mapNotNull { ch ->
            val w = ch.jsonObject["web"] as? JsonObject ?: return@mapNotNull null
            val url = (w["uri"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            Source((w["title"] as? JsonPrimitive)?.contentOrNull ?: hostOf(url), url)
        }.distinctBy { it.url }
        return Answer(text, sources, "Gemini · Google Search")
    }

    /** Gemini reads images, PDFs, text and audio itself; other documents go in as their extracted text. */
    private const val MOST_ALONG = 12L * 1024 * 1024

    /** A photo no bigger than an AI can use, turned the right way up, or null if it can't be opened. */
    private fun photo(f: java.io.File, max: Int): ByteArray? = runCatching {
        val b = com.masterchief.v2.docs.PhotoIndex.load(f.path, max) ?: return@runCatching null
        java.io.ByteArrayOutputStream().also { b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, it); b.recycle() }.toByteArray()
    }.getOrNull()

    private suspend fun filePart(c: Context, a: Attachment, room: Long): JsonObject {
        val m = a.mime.lowercase()
        val direct = m.startsWith("image/") || m == "application/pdf" || m.startsWith("text/") || m.startsWith("audio/")
        if (m.startsWith("image/") && a.file.length() > 1_500_000) photo(a.file, 1500)?.let { small ->
            if (small.size <= room) return buildJsonObject {
                put("inlineData", buildJsonObject { put("mimeType", "image/jpeg"); put("data", android.util.Base64.encodeToString(small, android.util.Base64.NO_WRAP)) })
            }
        }
        if (direct && a.file.length() <= room) {
            val b64 = withContext(Dispatchers.IO) { android.util.Base64.encodeToString(a.file.readBytes(), android.util.Base64.NO_WRAP) }
            return buildJsonObject {
                put("inlineData", buildJsonObject { put("mimeType", if (m.startsWith("text/")) "text/plain" else m); put("data", b64) })
            }
        }
        return buildJsonObject { put("text", fileText(c, a)) }
    }

    /** What the phone worked out from the tables in a file that Gemini opens itself. */
    private suspend fun figures(c: Context, a: Attachment): JsonObject? {
        if (a.mime.lowercase().let { it != "application/pdf" && it != "text/csv" }) return null
        val t = com.masterchief.v2.docs.Docs.facts(c, a.file).take(9_000)
        return if (t.isBlank()) null else buildJsonObject { put("text", "About \"${a.name}\":\n$t") }
    }

    /** A file as text for a model that can't open it directly. */
    private suspend fun fileText(c: Context, a: Attachment): String {
        val text = runCatching { com.masterchief.v2.docs.Docs.forModel(c, a.file, 60_000) }.getOrDefault("")
        var seen = ""
        if (a.mime.startsWith("image/")) {
            seen = runCatching {
                val jpeg = photo(a.file, 1600) ?: return@runCatching ""
                SpartanApp.instance.router.vision("Describe this image in full detail, including all text in it.", jpeg)
            }.getOrDefault("")
        }
        return "ATTACHED FILE \"${a.name}\":\n" + listOf(seen, text).filter { it.isNotBlank() }.joinToString("\n\n")
            .ifBlank { "(no readable text could be taken from this file)" }
    }

    private fun turn(role: String, text: String) = buildJsonObject {
        put("role", role); put("parts", buildJsonArray { add(buildJsonObject { put("text", text) }) })
    }

    /** Spartan searches and reads pages itself; the user's own AI model writes the answer. */
    private suspend fun researched(c: Context, question: String, history: List<Turn>, brief: Boolean, files: List<Attachment>): Answer {
        val query = if (history.isEmpty()) question else "${history.last().question} — $question"
        val attached = files.map { fileText(c, it) }
        val hits = runCatching { search(query, 8) }.getOrDefault(emptyList())
        if (hits.isEmpty() && attached.isEmpty()) throw AiException("Spartan's own search found nothing either")
        val pages = coroutineScope {
            hits.filter { "news.google.com" !in it.url }.take(3).map { h -> h to async { withTimeoutOrNull(9000) { runCatching { read(h.url, 3500) }.getOrNull() } } }.associate { (h, page) -> h.url to page.await() }
        }
        val brief0 = buildString {
            hits.forEachIndexed { i, h ->
                append("[${i + 1}] ${h.title} — ${h.url}\n${h.snippet}\n")
                pages[h.url]?.takeIf { it.isNotBlank() }?.let { append("Page text: ").append(it).append('\n') }
                append('\n')
            }
        }
        val system = systemText(brief) + "\nAnswer ONLY from the web sources below; cite them inline like [1], [2]. " +
            "If they don't cover the question, say what's missing. For news, use the newest and give their dates.\n\nWEB SOURCES (searched just now):\n$brief0" +
            (if (attached.isEmpty()) "" else "\n\nThe user attached these files — answer about them, using the web sources for context:\n" + attached.joinToString("\n\n"))
        val msgs = history.takeLast(4).flatMap { listOf(ChatMessage(true, it.question), ChatMessage(false, it.answer.take(3000))) } +
            ChatMessage(true, question)
        val reply = SpartanApp.instance.router.chat(Role.CORTANA, system, msgs)
        return Answer(reply.text.trim(), hits.map { Source(it.title, it.url) }, "Web search · ${reply.model.label}")
    }

    // ---------------------------------------------------------------- search & read

    /** Web results: DuckDuckGo first. It often turns apps away, so Bing, Google News, the crypto news feeds and Wikipedia stand by. */
    suspend fun search(query: String, n: Int = 8): List<Hit> {
        requireOn()
        if (NewsRules.general(query)) headlines(read = false).takeIf { it.size >= 3 }?.let { l ->
            val f = SimpleDateFormat("EEE d MMM HH:mm", Locale.UK)
            return l.take(n).map { Hit(it.title, it.url, "${f.format(Date(it.time))} · ${it.outlets.take(4).joinToString(", ")}. ${it.detail} ${it.also.joinToString("; ")}".trim()) }
        }
        val short = WebRules.terms(query)
        suspend fun from(block: suspend () -> List<Hit>) = withTimeoutOrNull(12_000) {
            try { block() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: com.masterchief.v2.ai.StoppedByUser) { throw e } catch (e: Exception) { emptyList() }
        } ?: emptyList()
        val news = WebRules.isNews(query); val crypto = WebRules.isCrypto(query)
        // ordinary search results carry no dates, and old pages come up as if they were news
        if (news) {
            suspend fun dated(days: Int) = from {
                WebRules.feed(Http.text("https://news.google.com/rss/search?hl=en-GB&gl=GB&ceid=GB:en&q=${enc("$short when:${days}d")}", mapOf("User-Agent" to UA)))
                    .filter { NewsRules.fresh(it.date, System.currentTimeMillis(), (days + 1) * 86_400_000L) }.map { Hit(clean(it.title), it.url, clean(it.text).take(300)) }
            }
            val coins = if (crypto) from { com.masterchief.v2.finance.Market.news().filter { System.currentTimeMillis() - it.time < 2 * 86_400_000L }.map { Hit("${it.title} — ${it.source}", it.link, SimpleDateFormat("EEE d MMM HH:mm", Locale.UK).format(Date(it.time)) + " · " + it.summary) } } else emptyList()
            val found = dated(2).let { if (it.size + coins.size >= 3) it else dated(7) }
            val both = (0 until maxOf(found.size, coins.size)).flatMap { i -> listOfNotNull(coins.getOrNull(i), found.getOrNull(i)) }.distinctBy { it.url }
            if (both.size >= 2) return both.take(n)
        }
        val ddg = from { duck(short) }
        if (ddg.size >= 3) return ddg.take(n)
        val lists = coroutineScope {
            listOf(
                async { if (crypto) from { com.masterchief.v2.finance.Market.news().map { Hit("${it.title} — ${it.source}", it.link, it.summary) } } else emptyList() },
                async { if (news || crypto) from { feed("https://news.google.com/rss/search?hl=en-GB&gl=GB&ceid=GB:en&q=${enc("$short when:2d")}") } else emptyList() },
                async { from { feed("https://www.bing.com/search?format=rss&q=${enc(short)}") } },
                async { if (news) emptyList() else from { wikipedia(short) } },
            ).awaitAll()
        }
        // a few from each, so one source doesn't crowd out the others
        val mixed = (0 until (lists.maxOfOrNull { it.size } ?: 0)).flatMap { i -> lists.mapNotNull { it.getOrNull(i) } }
        return (ddg + mixed).distinctBy { it.url }.take(n)
    }

    /** Big news sites that are free to read, each with its own dated headline feeds. */
    private val SITES = listOf(
        "BBC" to "https://feeds.bbci.co.uk/news/rss.xml", "Sky News" to "https://feeds.skynews.com/feeds/rss/home.xml", "Al Jazeera" to "https://www.aljazeera.com/xml/rss/all.xml",
        "BBC" to "https://feeds.bbci.co.uk/news/world/rss.xml", "Sky News" to "https://feeds.skynews.com/feeds/rss/world.xml",
    )
    @Volatile private var todays: Pair<Long, List<NewsRules.Story>> = 0L to emptyList()

    /** The day's news from the big sites, ordered by how widely it is reported (Google News). [read]: the main stories are opened and read too. */
    private suspend fun headlines(read: Boolean): List<NewsRules.Story> = coroutineScope {
        val kept = todays
        if (System.currentTimeMillis() - kept.first < 10 * 60_000L && (!read || kept.second.any { it.article.isNotBlank() })) return@coroutineScope kept.second
        suspend fun page(url: String, ms: Long) = withTimeoutOrNull(ms) {
            try { Http.text(url, mapOf("User-Agent" to UA)) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: com.masterchief.v2.ai.StoppedByUser) { throw e } catch (e: Exception) { null }
        }.orEmpty()
        val g = listOf("https://news.google.com/rss?hl=en-GB&gl=GB&ceid=GB:en", "https://news.google.com/rss/headlines/section/topic/WORLD?hl=en-GB&gl=GB&ceid=GB:en")
            .map { async(Dispatchers.IO) { WebRules.feed(page(it, 12_000)).take(25) } }
        val p = SITES.map { (name, url) -> async(Dispatchers.IO) { WebRules.feed(page(url, 12_000)).take(25).map { name to it } } }
        val all = NewsRules.stories(g.awaitAll().flatten(), p.awaitAll().flatten(), System.currentTimeMillis())
        val open = if (read) all.take(14).filter { it.readable }.take(9) else emptyList()
        val texts = open.map { s -> async(Dispatchers.IO) { s.url to NewsRules.article(page(s.url, 10_000)) } }.awaitAll().toMap()
        all.map { it.copy(article = texts[it.url].orEmpty()) }.also { if (it.size >= 3) todays = System.currentTimeMillis() to it }
    }

    private suspend fun feed(url: String) = WebRules.feed(Http.text(url, mapOf("User-Agent" to UA))).take(10).map { Hit(clean(it.title), it.url, clean(it.text).take(300)) }

    private suspend fun duck(query: String): List<Hit> {
        val html = runCatching { Http.text("https://html.duckduckgo.com/html/?q=${enc(query)}", mapOf("User-Agent" to UA)) }.getOrDefault("")
        val out = mutableListOf<Hit>()
        val link = Regex("""<a[^>]*class="result__a"[^>]*href="([^"]+)"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
        val snip = Regex("""class="result__snippet"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
        val links = link.findAll(html).toList()
        val snips = snip.findAll(html).toList()
        links.forEachIndexed { i, m ->
            val url = realUrl(m.groupValues[1]) ?: return@forEachIndexed
            if ("duckduckgo.com/y.js" in url) return@forEachIndexed   // adverts
            out += Hit(clean(m.groupValues[2]), url, snips.getOrNull(i)?.groupValues?.get(1)?.let(::clean).orEmpty())
        }
        if (out.isNotEmpty()) return out
        // the lighter page, if the main one was refused
        val lite = runCatching { Http.text("https://lite.duckduckgo.com/lite/?q=${enc(query)}", mapOf("User-Agent" to UA)) }.getOrDefault("")
        val l2 = Regex("""<a[^>]*href="([^"]+)"[^>]*class=['"]result-link['"][^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL).findAll(lite).toList()
        val s2 = Regex("""class=['"]result-snippet['"][^>]*>(.*?)</td>""", RegexOption.DOT_MATCHES_ALL).findAll(lite).toList()
        l2.forEachIndexed { i, m ->
            val url = realUrl(m.groupValues[1]) ?: return@forEachIndexed
            out += Hit(clean(m.groupValues[2]), url, s2.getOrNull(i)?.groupValues?.get(1)?.let(::clean).orEmpty())
        }
        return out
    }

    private fun realUrl(href: String): String? {
        val h = href.replace("&amp;", "&")
        val u = Regex("[?&]uddg=([^&]+)").find(h)?.groupValues?.get(1)?.let { URLDecoder.decode(it, "UTF-8") }
            ?: (if (h.startsWith("//")) "https:$h" else h)
        return u.takeIf { it.startsWith("http") }
    }

    private suspend fun wikipedia(query: String): List<Hit> {
        val r = Http.get("https://en.wikipedia.org/w/api.php?action=query&list=search&format=json&srlimit=5&srsearch=${enc(query)}").jsonObject
        return ((r["query"] as? JsonObject)?.get("search") as? JsonArray).orEmpty().mapNotNull {
            val o = it.jsonObject
            val title = (o["title"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            Hit("$title — Wikipedia", "https://en.wikipedia.org/wiki/" + enc(title.replace(' ', '_')).replace("+", "_"),
                clean((o["snippet"] as? JsonPrimitive)?.contentOrNull.orEmpty()))
        }
    }

    /** The readable text of a web page (scripts, menus and markup removed). */
    suspend fun read(url: String, max: Int = 8000): String = withContext(Dispatchers.IO) {
        requireOn()
        if (!url.startsWith("http://") && !url.startsWith("https://")) throw AiException("Only web (http/https) addresses can be read")
        val html = Http.text(url, mapOf("User-Agent" to UA))
        val title = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)).find(html)?.groupValues?.get(1)?.let(::clean)
        var body = html
        listOf("script", "style", "noscript", "svg", "nav", "footer", "header", "form", "aside").forEach { t ->
            body = body.replace(Regex("<$t\\b.*?</$t>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)), " ")
        }
        body = body.replace(Regex("<(br|/p|/div|/li|/h[1-6]|/tr)[^>]*>", RegexOption.IGNORE_CASE), "\n")
        val text = clean(body, keepLines = true)
        ((title?.let { "$it\n\n" } ?: "") + text).take(max)
    }

    private fun clean(s: String, keepLines: Boolean = false): String {
        var t = s.replace(Regex("<[^>]+>"), " ")
            .replace("&nbsp;", " ").replace("&amp;", "&").replace("&quot;", "\"").replace("&#x27;", "'").replace("&#39;", "'")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&rsquo;", "'").replace("&lsquo;", "'").replace("&ldquo;", "\"")
            .replace("&rdquo;", "\"").replace("&mdash;", "—").replace("&ndash;", "–").replace("&hellip;", "…")
            .replace(Regex("&#(\\d+);")) { m -> m.groupValues[1].toIntOrNull()?.let { String(Character.toChars(it)) } ?: "" }
        t = if (keepLines) t.replace(Regex("[ \\t\\x0B\\f\\r]+"), " ").replace(Regex("\\s*\\n\\s*(\\n\\s*)+"), "\n\n").trim()
        else t.replace(Regex("\\s+"), " ").trim()
        return t
    }

    fun hostOf(url: String) = runCatching { java.net.URI(url).host?.removePrefix("www.") }.getOrNull() ?: url

    // ---------------------------------------------------------------- Gemini model

    /** A model whose allowance is used up isn't asked again for a while. */
    private fun resting(c: Context, m: String) = System.currentTimeMillis() < c.getSharedPreferences("web", 0).getLong("rest_$m", 0)
    private fun rest(c: Context, m: String) = c.getSharedPreferences("web", 0).edit().putLong("rest_$m", System.currentTimeMillis() + 20 * 60_000L).apply()

    /** The general Gemini Flash models on the key, newest first with a different version next (cached for a week). */
    private suspend fun models(c: Context, key: String): List<String> {
        val p = c.getSharedPreferences("web", 0)
        p.getString("models", null)?.let { if (System.currentTimeMillis() - p.getLong("models_at", 0) < 7 * 86_400_000L) return it.split(",") }
        val names = runCatching {
            Http.get("$GEM/models?pageSize=1000", mapOf("x-goog-api-key" to key)).jsonObject["models"]!!.jsonArray.mapNotNull {
                (it.jsonObject["name"] as? JsonPrimitive)?.contentOrNull?.removePrefix("models/")
            }
        }.getOrNull() ?: return emptyList()
        fun ver(n: String) = Regex("gemini-(\\d+(?:\\.\\d+)?)").find(n)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
        val pick = names.filter {
            it.startsWith("gemini") && it.contains("flash") &&
                listOf("tts", "image", "live", "audio", "embedding", "thinking", "translate", "robot", "computer").none { x -> it.contains(x) }
        }.sortedWith(compareByDescending<String> { ver(it) }.thenBy { it.contains("preview") || it.contains("exp") }.thenBy { it.contains("lite") })
            .let { l -> (l.distinctBy { ver(it) } + l).distinct().take(6) }
        if (pick.isNotEmpty()) p.edit().putString("models", pick.joinToString(",")).putLong("models_at", System.currentTimeMillis()).apply()
        return pick
    }

    // ---------------------------------------------------------------- tools for Cortana and Chief

    /** web_search tool: a sourced summary for the AI to use in its reply. */
    suspend fun toolSearch(c: Context, query: String): String {
        requireOn()
        if (NewsRules.general(query)) headlines(read = true).let { if (it.size >= 3) return NewsRules.text(it, System.currentTimeMillis()) }
        val a = ask(c, query, brief = false)
        return a.text + "\n\nSources:\n" + a.sources.take(8).mapIndexed { i, s -> "${i + 1}. ${s.title} — ${s.url}" }.joinToString("\n") +
            "\n(via ${a.via}; searched ${today()})"
    }
}
