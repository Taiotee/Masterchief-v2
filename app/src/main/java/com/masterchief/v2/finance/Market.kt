package com.masterchief.v2.finance

import android.content.Context
import android.util.Xml
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.ai.ChatMessage
import com.masterchief.v2.ai.Http
import com.masterchief.v2.ai.Role
import com.masterchief.v2.sound.Sfx
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.abs

/** Live crypto prices, charts and news — Solana first. Prices from CoinGecko, with Binance as a fallback. */
object Market {

    data class Coin(val id: String, val symbol: String, val name: String)

    data class Quote(
        val coin: Coin, val price: Double, val ch1h: Double?, val ch24h: Double?, val ch7d: Double?,
        val vol24h: Double?, val mcap: Double?, val high24h: Double?, val low24h: Double?,
        val ath: Double?, val fromAth: Double?, val rank: Int?, val source: String,
    )

    private const val CG = "https://api.coingecko.com/api/v3"
    private const val PREFS = "markets"
    val SOL = Coin("solana", "SOL", "Solana")

    private val known = mapOf(
        "sol" to Coin("solana", "SOL", "Solana"), "solana" to Coin("solana", "SOL", "Solana"),
        "btc" to Coin("bitcoin", "BTC", "Bitcoin"), "bitcoin" to Coin("bitcoin", "BTC", "Bitcoin"),
        "eth" to Coin("ethereum", "ETH", "Ethereum"), "ethereum" to Coin("ethereum", "ETH", "Ethereum"),
        "usdt" to Coin("tether", "USDT", "Tether"), "usdc" to Coin("usd-coin", "USDC", "USD Coin"),
        "bnb" to Coin("binancecoin", "BNB", "BNB"), "xrp" to Coin("ripple", "XRP", "XRP"),
        "ada" to Coin("cardano", "ADA", "Cardano"), "doge" to Coin("dogecoin", "DOGE", "Dogecoin"),
        "ton" to Coin("the-open-network", "TON", "Toncoin"), "trx" to Coin("tron", "TRX", "TRON"),
        "avax" to Coin("avalanche-2", "AVAX", "Avalanche"), "dot" to Coin("polkadot", "DOT", "Polkadot"),
        "link" to Coin("chainlink", "LINK", "Chainlink"), "ltc" to Coin("litecoin", "LTC", "Litecoin"),
        "sui" to Coin("sui", "SUI", "Sui"), "near" to Coin("near", "NEAR", "NEAR"),
        "jup" to Coin("jupiter-exchange-solana", "JUP", "Jupiter"), "bonk" to Coin("bonk", "BONK", "Bonk"),
        "wif" to Coin("dogwifcoin", "WIF", "dogwifhat"), "jto" to Coin("jito-governance-token", "JTO", "Jito"),
        "pyth" to Coin("pyth-network", "PYTH", "Pyth Network"), "ray" to Coin("raydium", "RAY", "Raydium"),
        "pepe" to Coin("pepe", "PEPE", "Pepe"), "shib" to Coin("shiba-inu", "SHIB", "Shiba Inu"),
    )

    // ---------------------------------------------------------------- json helpers

    private fun JsonElement?.d(): Double? = (this as? JsonPrimitive)?.doubleOrNull
    private fun JsonObject.d(k: String) = this[k].d()
    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    private val headers = mapOf("Accept" to "application/json", "User-Agent" to "SpartanOS")

    // ---------------------------------------------------------------- coins & watchlist

    /** "SOL", "solana", "jupiter" → the coin. */
    suspend fun resolve(c: Context, query: String): Coin? {
        val q = query.trim().lowercase().removePrefix("$")
        if (q.isEmpty()) return SOL
        known[q]?.let { return it }
        saved(c)[q]?.let { return it }
        saved(c).values.firstOrNull { it.symbol.equals(q, true) || it.name.equals(q, true) }?.let { return it }
        val r = runCatching { Http.get("$CG/search?query=${URLEncoder.encode(q, "UTF-8")}", headers).jsonObject["coins"]?.jsonArray }.getOrNull() ?: return null
        val best = r.map { it.jsonObject }.sortedWith(compareByDescending<JsonObject> { it.s("symbol").equals(q, true) }
            .thenBy { (it["market_cap_rank"] as? JsonPrimitive)?.intOrNull ?: 99_999 }).firstOrNull() ?: return null
        val coin = Coin(best.s("id") ?: return null, (best.s("symbol") ?: q).uppercase(), best.s("name") ?: q)
        remember(c, coin)
        return coin
    }

    private fun saved(c: Context): Map<String, Coin> = runCatching {
        val o = JSONObject(c.getSharedPreferences(PREFS, 0).getString("coins", "{}") ?: "{}")
        o.keys().asSequence().associateWith { k -> o.getJSONObject(k).let { Coin(it.getString("id"), it.getString("s"), it.getString("n")) } }
    }.getOrDefault(emptyMap())

    private fun remember(c: Context, coin: Coin) {
        val p = c.getSharedPreferences(PREFS, 0)
        val o = JSONObject(p.getString("coins", "{}") ?: "{}")
        o.put(coin.id, JSONObject().put("id", coin.id).put("s", coin.symbol).put("n", coin.name))
        p.edit().putString("coins", o.toString()).apply()
    }

    fun coinById(c: Context, id: String): Coin = known.values.firstOrNull { it.id == id } ?: saved(c)[id] ?: Coin(id, id.take(5).uppercase(), id)

    fun watchlist(c: Context): List<Coin> {
        val ids = c.getSharedPreferences(PREFS, 0).getString("watch", null)?.split(',')?.filter { it.isNotBlank() } ?: listOf("solana", "bitcoin")
        return ids.map { coinById(c, it) }
    }

    fun setWatch(c: Context, coin: Coin, on: Boolean): String {
        remember(c, coin)
        val ids = watchlist(c).map { it.id }.toMutableList()
        if (on && coin.id !in ids) ids += coin.id
        if (!on) ids.remove(coin.id)
        c.getSharedPreferences(PREFS, 0).edit().putString("watch", ids.joinToString(",")).apply()
        return if (on) "${coin.name} (${coin.symbol}) is on your watchlist." else "Removed ${coin.name} from your watchlist."
    }

    // ---------------------------------------------------------------- fiat

    private val supportedFiat = setOf("usd", "ngn", "gbp", "eur", "kes", "ghs", "zar", "inr", "cad", "aud", "jpy", "cny", "brl", "aed")

    fun fiat(c: Context): String = c.getSharedPreferences(PREFS, 0).getString("fiat", null)
        ?: Ledger.defaultCurrency().lowercase().takeIf { it in supportedFiat } ?: "usd"

    fun setFiat(c: Context, code: String): String {
        val f = code.lowercase().trim()
        if (f !in supportedFiat) return "Unsupported currency. Use one of: ${supportedFiat.joinToString { it.uppercase() }}"
        c.getSharedPreferences(PREFS, 0).edit().putString("fiat", f).apply()
        return "Prices will also show in ${f.uppercase()}."
    }

    @Volatile private var fiatRate: Triple<String, Double, Long>? = null

    /** How many of the user's currency one US dollar buys (1.0 for USD). */
    suspend fun usdTo(c: Context): Double {
        val f = fiat(c)
        if (f == "usd") return 1.0
        fiatRate?.let { (cur, r, t) -> if (cur == f && System.currentTimeMillis() - t < 3_600_000L) return r }
        val r = runCatching { Http.get("$CG/simple/price?ids=tether&vs_currencies=$f", headers).jsonObject["tether"]?.jsonObject?.d(f) }.getOrNull()
        if (r != null && r > 0) fiatRate = Triple(f, r, System.currentTimeMillis())
        return r ?: fiatRate?.second ?: 1.0
    }

    // ---------------------------------------------------------------- prices

    @Volatile private var quoteCache: Pair<Long, Map<String, Quote>> = 0L to emptyMap()

    /** Quotes in US dollars for the given coins (cached for a minute). */
    suspend fun quotes(c: Context, coins: List<Coin>): Map<String, Quote> {
        val fresh = System.currentTimeMillis() - quoteCache.first < 60_000L
        if (fresh && coins.all { it.id in quoteCache.second }) return quoteCache.second
        val ids = coins.joinToString(",") { it.id }
        val got = runCatching {
            Http.get("$CG/coins/markets?vs_currency=usd&ids=$ids&price_change_percentage=1h,24h,7d", headers).jsonArray.mapNotNull { e ->
                val o = e.jsonObject
                val coin = coins.firstOrNull { it.id == o.s("id") } ?: return@mapNotNull null
                Quote(
                    coin, o.d("current_price") ?: return@mapNotNull null, o.d("price_change_percentage_1h_in_currency"),
                    o.d("price_change_percentage_24h_in_currency") ?: o.d("price_change_percentage_24h"), o.d("price_change_percentage_7d_in_currency"),
                    o.d("total_volume"), o.d("market_cap"), o.d("high_24h"), o.d("low_24h"), o.d("ath"), o.d("ath_change_percentage"),
                    (o["market_cap_rank"] as? JsonPrimitive)?.intOrNull, "CoinGecko",
                )
            }.associateBy { it.coin.id }
        }.getOrNull().orEmpty()
        val missing = coins.filter { it.id !in got }
        val fallback = missing.mapNotNull { binanceQuote(it) }.associateBy { it.coin.id }
        val all = quoteCache.second + got + fallback
        if (got.isNotEmpty() || fallback.isNotEmpty()) quoteCache = System.currentTimeMillis() to all
        return all
    }

    suspend fun quote(c: Context, coin: Coin): Quote? = quotes(c, listOf(coin))[coin.id]

    private suspend fun binanceQuote(coin: Coin): Quote? = runCatching {
        val o = Http.get("https://api.binance.com/api/v3/ticker/24hr?symbol=${coin.symbol.uppercase()}USDT", headers).jsonObject
        Quote(
            coin, o.s("lastPrice")!!.toDouble(), null, o.s("priceChangePercent")?.toDoubleOrNull(), null,
            o.s("quoteVolume")?.toDoubleOrNull(), null, o.s("highPrice")?.toDoubleOrNull(), o.s("lowPrice")?.toDoubleOrNull(),
            null, null, null, "Binance",
        )
    }.getOrNull()

    /** Price history: (time, price) points. days = 1, 7, 30, 90 or 365. */
    suspend fun chart(coin: Coin, days: Int): List<Pair<Long, Double>> {
        val cg = runCatching {
            Http.get("$CG/coins/${coin.id}/market_chart?vs_currency=usd&days=$days", headers).jsonObject["prices"]!!.jsonArray.mapNotNull { p ->
                val a = p.jsonArray
                val t = a[0].d()?.toLong() ?: return@mapNotNull null
                val v = a[1].d() ?: return@mapNotNull null
                t to v
            }
        }.getOrNull()
        if (!cg.isNullOrEmpty()) return cg
        val (interval, limit) = when { days <= 1 -> "15m" to 96; days <= 7 -> "1h" to 168; days <= 30 -> "4h" to 180; days <= 90 -> "12h" to 180; else -> "1d" to 365 }
        return runCatching {
            Http.get("https://api.binance.com/api/v3/klines?symbol=${coin.symbol.uppercase()}USDT&interval=$interval&limit=$limit", headers).jsonArray.mapNotNull { k ->
                val a = k.jsonArray
                (a[0].d()?.toLong() ?: return@mapNotNull null) to ((a[4] as JsonPrimitive).contentOrNull?.toDoubleOrNull() ?: return@mapNotNull null)
            }
        }.getOrDefault(emptyList())
    }

    /** Today's 24h volume compared with its average over the last week (2.0 = double the usual). */
    suspend fun volumeRatio(coin: Coin): Double? = runCatching {
        val vols = Http.get("$CG/coins/${coin.id}/market_chart?vs_currency=usd&days=7", headers).jsonObject["total_volumes"]!!.jsonArray
            .mapNotNull { it.jsonArray[1].d() }
        if (vols.size < 10) return null
        vols.last() / vols.dropLast(1).average()
    }.getOrNull()

    // ---------------------------------------------------------------- formatting

    fun usd(v: Double): String = when {
        v >= 1000 -> "$" + "%,.0f".format(v)
        v >= 1 -> "$" + "%,.2f".format(v)
        v >= 0.01 -> "$" + "%.4f".format(v)
        else -> "$" + "%.8f".format(v).trimEnd('0')
    }

    fun big(v: Double): String = when {
        v >= 1e12 -> "$" + "%.2fT".format(v / 1e12)
        v >= 1e9 -> "$" + "%.2fB".format(v / 1e9)
        v >= 1e6 -> "$" + "%.1fM".format(v / 1e6)
        else -> usd(v)
    }

    fun pct(v: Double?): String = v?.let { (if (it >= 0) "+" else "") + "%.2f".format(it) + "%" } ?: "—"

    suspend fun local(c: Context, usdValue: Double): String? {
        val f = fiat(c)
        if (f == "usd") return null
        return Ledger.money(usdValue * usdTo(c), f.uppercase())
    }

    suspend fun describe(c: Context, coin: Coin): String {
        val q = quote(c, coin) ?: return "Couldn't get a price for ${coin.name} right now (no connection, or the price services are busy)."
        val week = chart(coin, 7)
        val sb = StringBuilder("${coin.name} (${coin.symbol}): ${usd(q.price)}")
        local(c, q.price)?.let { sb.append(" ≈ $it") }
        sb.append("\nChange: 1h ${pct(q.ch1h)} · 24h ${pct(q.ch24h)} · 7d ${pct(q.ch7d)}")
        if (q.high24h != null && q.low24h != null) sb.append("\n24h range: ${usd(q.low24h)} – ${usd(q.high24h)}")
        if (week.isNotEmpty()) sb.append("\n7-day range: ${usd(week.minOf { it.second })} – ${usd(week.maxOf { it.second })}")
        q.vol24h?.let { sb.append("\n24h volume: ${big(it)}") }
        q.mcap?.let { sb.append(" · market cap: ${big(it)}${q.rank?.let { r -> " (#$r)" } ?: ""}") }
        if (q.ath != null && q.fromAth != null) sb.append("\nAll-time high: ${usd(q.ath)} (now ${pct(q.fromAth)} from it)")
        sb.append("\nSource: ${q.source}, live.")
        return sb.toString()
    }

    // ---------------------------------------------------------------- news

    data class News(val title: String, val link: String, val time: Long, val source: String, val summary: String)

    private val feeds = listOf(
        "CoinDesk" to "https://www.coindesk.com/arc/outboundfeeds/rss/",
        "Cointelegraph" to "https://cointelegraph.com/rss",
        "Decrypt" to "https://decrypt.co/feed",
    )
    @Volatile private var newsCache: Pair<Long, List<News>> = 0L to emptyList()

    suspend fun news(): List<News> {
        if (System.currentTimeMillis() - newsCache.first < 20 * 60_000L && newsCache.second.isNotEmpty()) return newsCache.second
        val all = coroutineScope {
            feeds.map { (name, url) -> async(Dispatchers.IO) { runCatching { parseRss(name, Http.text(url)) }.getOrDefault(emptyList()) } }.awaitAll().flatten()
        }.distinctBy { it.title.lowercase() }.sortedByDescending { it.time }
        if (all.isNotEmpty()) newsCache = System.currentTimeMillis() to all
        return all.ifEmpty { newsCache.second }
    }

    private fun parseRss(source: String, xml: String): List<News> {
        val out = mutableListOf<News>()
        val p = Xml.newPullParser()
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        p.setInput(StringReader(xml))
        var inItem = false
        var title = ""; var link = ""; var date = ""; var desc = ""
        var tag = ""
        val fmts = listOf("EEE, dd MMM yyyy HH:mm:ss Z", "EEE, dd MMM yyyy HH:mm:ss zzz", "EEE, d MMM yyyy HH:mm:ss Z")
        runCatching { while (p.eventType != XmlPullParser.END_DOCUMENT && out.size < 40) {
            when (p.eventType) {
                XmlPullParser.START_TAG -> {
                    tag = p.name
                    if (tag == "item") { inItem = true; title = ""; link = ""; date = ""; desc = "" }
                }
                XmlPullParser.TEXT -> if (inItem) {
                    val t = p.text.orEmpty()
                    when (tag) { "title" -> title += t; "link" -> link += t; "pubDate" -> date += t; "description" -> desc += t }
                }
                XmlPullParser.END_TAG -> {
                    if (p.name == "item" && title.isNotBlank()) {
                        val time = fmts.firstNotNullOfOrNull { f -> runCatching { SimpleDateFormat(f, Locale.US).parse(date.trim())?.time }.getOrNull() }
                            ?: System.currentTimeMillis()
                        val clean = desc.replace(Regex("<[^>]+>"), " ").replace(Regex("&[a-z#0-9]+;"), " ").replace(Regex("\\s+"), " ").trim()
                        out += News(title.trim(), link.trim(), time, source, clean.take(240))
                        inItem = false
                    }
                    tag = ""
                }
            }
            p.next()
        } }
        return out
    }

    /** Headlines about these coins (by name or ticker) or the whole crypto market. */
    fun about(items: List<News>, coins: List<Coin>, includeMarket: Boolean = true): List<News> = items.filter { n ->
        val t = n.title + " " + n.summary
        coins.any { c -> Regex("\\b(${Regex.escape(c.name)}|${Regex.escape(c.symbol)})\\b", if (c.symbol.length <= 3) emptySet<RegexOption>() else setOf(RegexOption.IGNORE_CASE)).containsMatchIn(t) || t.contains(c.name, true) } ||
            (includeMarket && Regex("crypto market|bitcoin|\\bsec\\b|etf|stablecoin|exchange hack|liquidat", RegexOption.IGNORE_CASE).containsMatchIn(n.title))
    }

    suspend fun newsText(c: Context, coin: Coin?): String {
        val items = news()
        if (items.isEmpty()) return "Couldn't load crypto news right now."
        val list = if (coin != null) about(items, listOf(coin), includeMarket = false).ifEmpty { about(items, listOf(coin)) } else items
        val fmt = SimpleDateFormat("d MMM HH:mm", Locale.getDefault())
        return "CRYPTO NEWS${coin?.let { " — ${it.name}" } ?: ""} (CoinDesk, Cointelegraph, Decrypt):\n" +
            list.take(12).joinToString("\n") { "• ${fmt.format(it.time)} [${it.source}] ${it.title}${if (it.summary.isNotBlank()) " — ${it.summary.take(140)}" else ""}${if (it.link.startsWith("http")) " (${it.link})" else ""}" }
    }

    fun newsAlertsOn(c: Context) = c.getSharedPreferences(PREFS, 0).getBoolean("news_alerts", true)
    fun setNewsAlerts(c: Context, on: Boolean) = c.getSharedPreferences(PREFS, 0).edit().putBoolean("news_alerts", on).apply()

    /** Early warnings: fresh headlines likely to move the user's coins, judged by the quick AI. */
    suspend fun earlyWarnings(c: Context) {
        if (!newsAlertsOn(c)) return
        val p = c.getSharedPreferences(PREFS, 0)
        if (System.currentTimeMillis() - p.getLong("news_checked", 0) < 55 * 60_000L) return
        p.edit().putLong("news_checked", System.currentTimeMillis()).apply()
        val coins = (watchlist(c) + Holdings.coins(c)).distinctBy { it.id }
        val seen = JSONArray(p.getString("news_seen", "[]") ?: "[]").let { a -> (0 until a.length()).map { a.getString(it) }.toMutableSet() }
        val fresh = about(news(), coins).filter { it.time > System.currentTimeMillis() - 6 * 3_600_000L && it.link.ifBlank { it.title }.hashCode().toString() !in seen }.take(10)
        fresh.forEach { seen += it.link.ifBlank { it.title }.hashCode().toString() }
        p.edit().putString("news_seen", JSONArray(seen.toList().takeLast(400)).toString()).apply()
        if (fresh.isEmpty()) return
        val reply = runCatching {
            SpartanApp.instance.router.chat(
                Role.QUICK,
                "The user holds or watches: ${coins.joinToString { "${it.name} (${it.symbol})" }}. For each numbered headline, rate the likely " +
                    "short-term price impact on THOSE coins from -3 (very bad: hack, exploit, outage, ban, delisting, lawsuit) to +3 (very good: " +
                    "major approval, listing, big adoption). 0 = noise. Reply ONLY with a JSON array: [{\"i\":0,\"impact\":-2,\"coin\":\"SOL\",\"why\":\"under 15 words\"}].",
                listOf(ChatMessage(true, fresh.mapIndexed { i, n -> "$i. ${n.title} — ${n.summary.take(160)}" }.joinToString("\n"))),
            ).text
        }.getOrNull() ?: return
        val arr = runCatching { JSONArray(reply.substring(reply.indexOf('['), reply.lastIndexOf(']') + 1)) }.getOrNull() ?: return
        (0 until arr.length()).map { arr.getJSONObject(it) }.filter { abs(it.optInt("impact")) >= 2 }
            .sortedByDescending { abs(it.optInt("impact")) }.take(2).forEach { o ->
                val n = fresh.getOrNull(o.optInt("i")) ?: return@forEach
                val impact = o.optInt("impact")
                val coin = o.optString("coin").ifBlank { coins.first().symbol }
                MoneyWatch.notify(
                    c, (if (impact < 0) "⚠ Early warning: " else "📈 Heads-up: ") + coin,
                    "${n.title}\n${o.optString("why")} (${n.source})", 47000 + (n.title.hashCode() and 0xFFF),
                    if (impact < 0) Sfx.MARKET_DOWN else Sfx.MARKET_UP,
                    ask = "Explain this crypto news and what it could mean for my $coin: ${n.title}",
                    channel = "market_news", channelName = "Market news warnings",
                )
            }
    }
}
