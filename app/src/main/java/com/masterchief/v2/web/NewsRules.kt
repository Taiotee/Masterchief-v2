package com.masterchief.v2.web

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Today's news from headline feeds: only dated stories, the newest reports, told by whom. No Android code, so NewsRulesTest checks it on every build. */
internal object NewsRules {
    const val FRESH_MS = 36 * 3_600_000L

    data class Story(val title: String, val time: Long, val outlets: List<String>, val also: List<String>, val detail: String, val url: String)

    /** "news today", "top UK headlines": no subject, so the day's headlines answer it better than a search. */
    fun general(q: String): Boolean {
        if (!WebRules.isNews(q) || WebRules.isCrypto(q)) return false
        return Regex("[\\p{L}\\p{N}]+").findAll(q.lowercase()).map { it.value }.none { it !in PLAIN && !it.all(Char::isDigit) }
    }
    private val PLAIN = ("a an the and or of in on for from at to with me my is are was what s whats any all give tell show find get search summarise summarize summary please now right " +
        "news headline headlines story stories breaking latest top main major key biggest important most recent current today todays tonight yesterday this morning afternoon evening week day last past hours hour " +
        "general world worldwide global international national uk british britain united kingdom around happening happened update updates development developments live daily bulletin briefing sources source reported reporting verified trusted reliable " +
        "january february march april may june july august september october november december monday tuesday wednesday thursday friday saturday sunday st nd rd th").split(" ").toSet()

    fun time(date: String): Long? = listOf("EEE, d MMM yyyy HH:mm:ss Z", "EEE, d MMM yyyy HH:mm:ss zzz").firstNotNullOfOrNull {
        runCatching { SimpleDateFormat(it, Locale.US).parse(date.trim())?.time }.getOrNull()
    }

    fun fresh(date: String, now: Long, within: Long = FRESH_MS): Boolean = time(date)?.let { now - it in -3_600_000L..within } == true

    fun plain(s: String): String {
        var t = s
        repeat(2) { t = t.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'").replace("&nbsp;", " ").replace("&amp;", "&") }
        return t.replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
    }

    private fun words(t: String) = Regex("[\\p{L}\\p{N}]+").findAll(t.lowercase()).map { it.value }.filter { it.length > 3 }.toSet()
    private fun sameStory(a: Set<String>, b: Set<String>) = a.isNotEmpty() && b.isNotEmpty() && a.intersect(b).size.let { it >= 3 && it >= 0.5 * minOf(a.size, b.size) }

    /**
     * [google]: Google News entries, best first, each with the outlets that report it. [papers]: outlet name to entries that carry a
     * sentence of detail. Old and undated ones are left out, and the same story is told once.
     */
    fun stories(google: List<WebRules.Item>, papers: List<Pair<String, WebRules.Item>>, now: Long): List<Story> {
        val out = ArrayList<Pair<Set<String>, Story>>()
        val group = Regex("<a\\b[^>]*>(.*?)</a>(?:.*?<font[^>]*>(.*?)</font>)?", RegexOption.DOT_MATCHES_ALL)
        for (i in google) {
            if (!fresh(i.date, now)) continue
            val body = i.body.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
            val told = group.findAll(body).map { plain(it.groupValues[1]) to plain(it.groupValues[2]) }.filter { it.first.isNotBlank() && "Google News" !in it.first }.toList()
            val title = told.firstOrNull()?.first ?: plain(i.title).substringBeforeLast(" - ")
            val keys = words(title)
            if (out.any { sameStory(it.first, keys) }) continue
            val outlets = (told.map { it.second } + plain(i.title).substringAfterLast(" - ", "")).filter { it.isNotBlank() }.distinct()
            out += keys to Story(title, time(i.date)!!, outlets, told.drop(1).map { it.first }.distinct().take(3), "", i.url)
        }
        for ((name, i) in papers) {
            if (!fresh(i.date, now)) continue
            val title = plain(i.title); val keys = words(title); val detail = plain(i.body).take(280)
            val at = out.indexOfFirst { (k, s) -> sameStory(k, keys) || s.also.any { sameStory(words(it), keys) } }
            if (at >= 0) out[at].second.let { s -> out[at] = out[at].first to s.copy(outlets = (s.outlets + name).distinct(), detail = s.detail.ifBlank { detail }, url = if (s.detail.isBlank()) i.url else s.url) }
            else out += keys to Story(title, time(i.date)!!, listOf(name), emptyList(), detail, i.url)
        }
        // the most widely reported first; otherwise in the order the feeds put them
        return out.map { it.second }.withIndex().sortedBy { (n, s) -> n - 3 * minOf(s.outlets.size, 5) }.map { it.value }
    }

    fun text(l: List<Story>, now: Long, most: Int = 14): String {
        val f = SimpleDateFormat("EEE d MMM HH:mm", Locale.UK)
        return "TODAY'S HEADLINES, fetched ${f.format(Date(now))}. All are from the last day and a half; the most widely reported come first. This is current news: present it as that. " +
            "Tell only what is written here. For more on a story, use web_search with its subject.\n" +
            l.take(most).mapIndexed { i, s ->
                "${i + 1}. ${s.title} (${f.format(Date(s.time))}; ${s.outlets.take(4).joinToString(", ")})" + (if (s.detail.isBlank()) "" else "\n   ${s.detail}") +
                    (if (s.also.isEmpty()) "" else "\n   Also reported: ${s.also.joinToString("; ")}") + "\n   ${s.url}"
            }.joinToString("\n")
    }
}
