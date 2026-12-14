package com.masterchief.v2.finance

import android.content.Context
import com.masterchief.v2.sound.Sfx
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/** Price alerts: above / below a price, a % move in 1h or 24h, or a volume spike. Checked every 15 minutes. */
object PriceAlerts {

    data class A(
        val id: Int, val coinId: String, val symbol: String, val kind: String, val value: Double,
        val window: String, val repeat: Boolean, val lastFired: Long,
    )

    private const val PREFS = "markets"

    fun all(c: Context): List<A> = runCatching {
        val a = JSONArray(c.getSharedPreferences(PREFS, 0).getString("alerts", "[]"))
        (0 until a.length()).map { i ->
            a.getJSONObject(i).let {
                A(it.getInt("id"), it.getString("coin"), it.getString("sym"), it.getString("kind"), it.getDouble("v"),
                    it.optString("w", "24h"), it.optBoolean("rep"), it.optLong("fired"))
            }
        }
    }.getOrDefault(emptyList())

    private fun save(c: Context, list: List<A>) {
        val a = JSONArray()
        list.forEach {
            a.put(JSONObject().put("id", it.id).put("coin", it.coinId).put("sym", it.symbol).put("kind", it.kind).put("v", it.value)
                .put("w", it.window).put("rep", it.repeat).put("fired", it.lastFired))
        }
        c.getSharedPreferences(PREFS, 0).edit().putString("alerts", a.toString()).apply()
    }

    fun describe(a: A) = "#${a.id} ${a.symbol} " + when (a.kind) {
        "above" -> "rises above ${Market.usd(a.value)}"
        "below" -> "falls below ${Market.usd(a.value)}"
        "move" -> "moves ${"%.1f".format(a.value)}% or more in ${a.window}"
        else -> "volume hits ${"%.1f".format(a.value)}× its weekly average"
    } + (if (a.repeat) " (repeats)" else "")

    suspend fun add(c: Context, coin: Market.Coin, kind: String, value: Double, window: String?, repeat: Boolean): String {
        val k = when (kind.lowercase().trim()) {
            "above", "over", "rises above", "up" -> "above"
            "below", "under", "drops below", "falls below", "down" -> "below"
            "move", "change", "percent", "pct", "%" -> "move"
            "volume", "volume_spike", "volume spike" -> "volume"
            else -> return "Unknown alert type. Use above, below, move (percent) or volume (× normal)."
        }
        if (value <= 0) return "The alert needs a value above zero."
        val w = if (window?.contains("1") == true && window.contains("h") && !window.contains("24")) "1h" else "24h"
        val list = all(c)
        val a = A((list.maxOfOrNull { it.id } ?: 0) + 1, coin.id, coin.symbol, k, value, w, repeat, 0)
        save(c, list + a)
        Market.setWatch(c, coin, true)
        val now = Market.quote(c, coin)?.price
        val note = when {
            now == null -> ""
            k == "above" && now >= value -> " Note: ${coin.symbol} is already above that (${Market.usd(now)}), so it will fire on the next check."
            k == "below" && now <= value -> " Note: ${coin.symbol} is already below that (${Market.usd(now)}), so it will fire on the next check."
            else -> " ${coin.symbol} is ${Market.usd(now)} now."
        }
        FinanceWorker.schedule(c)
        return "Alert set: ${describe(a)}. Checked every 15 minutes.$note"
    }

    fun list(c: Context): String = all(c).let { l -> if (l.isEmpty()) "No price alerts set." else "PRICE ALERTS:\n" + l.joinToString("\n") { describe(it) } }

    fun cancel(c: Context, which: String): String {
        val list = all(c)
        val keep = when {
            which.equals("all", true) -> emptyList()
            which.trim().removePrefix("#").toIntOrNull() != null -> list.filter { it.id != which.trim().removePrefix("#").toInt() }
            else -> list.filterNot { it.symbol.equals(which.trim(), true) }
        }
        save(c, keep)
        val n = list.size - keep.size
        return if (n == 0) "No alert matched “$which”." else "Cancelled $n alert(s)."
    }

    /** Checks every alert against live prices; returns what fired. */
    suspend fun check(c: Context): List<String> {
        val list = all(c)
        if (list.isEmpty()) return emptyList()
        val coins = list.map { Market.coinById(c, it.coinId) }.distinctBy { it.id }
        val quotes = Market.quotes(c, coins)
        val now = System.currentTimeMillis()
        val fired = mutableListOf<String>()
        val next = mutableListOf<A>()
        for (a in list) {
            val q = quotes[a.coinId]
            if (q == null) { next += a; continue }
            val cool = when (a.kind) { "move" -> if (a.window == "1h") 2 * 3_600_000L else 8 * 3_600_000L; "volume" -> 12 * 3_600_000L; else -> 6 * 3_600_000L }
            if (now - a.lastFired < cool) { next += a; continue }
            var up = true
            val hit: String? = when (a.kind) {
                "above" -> if (q.price >= a.value) "${a.symbol} is above ${Market.usd(a.value)} — now ${Market.usd(q.price)} (24h ${Market.pct(q.ch24h)})" else null
                "below" -> if (q.price <= a.value) { up = false; "${a.symbol} fell below ${Market.usd(a.value)} — now ${Market.usd(q.price)} (24h ${Market.pct(q.ch24h)})" } else null
                "move" -> {
                    val ch = if (a.window == "1h") q.ch1h else q.ch24h
                    if (ch != null && abs(ch) >= a.value) { up = ch >= 0; "${a.symbol} ${if (ch >= 0) "jumped" else "dropped"} ${Market.pct(ch)} in ${a.window} — now ${Market.usd(q.price)}" } else null
                }
                else -> Market.volumeRatio(q.coin)?.takeIf { it >= a.value }?.let { r ->
                    up = (q.ch24h ?: 0.0) >= 0
                    "${a.symbol} trading volume is ${"%.1f".format(r)}× its weekly average — something's happening. Price ${Market.usd(q.price)} (24h ${Market.pct(q.ch24h)})"
                }
            }
            if (hit == null) { next += a; continue }
            fired += hit
            runCatching { com.masterchief.v2.extras.Medals.award(c, "spotter") }
            MoneyWatch.notify(
                c, "${if (up) "▲" else "▼"} ${a.symbol} alert", hit, 48000 + a.id,
                if (up) Sfx.MARKET_UP else Sfx.MARKET_DOWN,
                ask = "My ${a.symbol} alert fired: $hit. What's going on and what should I consider?",
                channel = if (up) "market_up" else "market_down", channelName = if (up) "Price alerts — rising" else "Price alerts — falling",
            )
            if (a.repeat || a.kind == "move" || a.kind == "volume") next += a.copy(lastFired = now)
        }
        save(c, next)
        return fired
    }
}

/** Coins the user holds outside a watched wallet (on an exchange, another wallet…), for portfolio-aware advice. */
object Holdings {
    data class H(val coinId: String, val symbol: String, val amount: Double, val where: String)
    private const val PREFS = "markets"

    fun all(c: Context): List<H> = runCatching {
        val a = JSONArray(c.getSharedPreferences(PREFS, 0).getString("holdings", "[]"))
        (0 until a.length()).map { i -> a.getJSONObject(i).let { H(it.getString("id"), it.getString("s"), it.getDouble("a"), it.optString("w")) } }
    }.getOrDefault(emptyList())

    fun coins(c: Context) = all(c).map { Market.coinById(c, it.coinId) }

    fun set(c: Context, coin: Market.Coin, amount: Double, where: String?): String {
        val w = where?.trim().orEmpty()
        val list = all(c).filterNot { it.coinId == coin.id && it.where.equals(w, true) }.toMutableList()
        if (amount > 0) list += H(coin.id, coin.symbol, amount, w)
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("id", it.coinId).put("s", it.symbol).put("a", it.amount).put("w", it.where)) }
        c.getSharedPreferences(PREFS, 0).edit().putString("holdings", a.toString()).apply()
        Market.setWatch(c, coin, true)
        return if (amount > 0) "Noted: ${"%,.4f".format(amount).trimEnd('0').trimEnd('.')} ${coin.symbol}${if (w.isNotEmpty()) " on $w" else ""}."
        else "Removed ${coin.symbol}${if (w.isNotEmpty()) " on $w" else ""} from your holdings."
    }
}
