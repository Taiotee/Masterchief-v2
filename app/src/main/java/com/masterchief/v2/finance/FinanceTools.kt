package com.masterchief.v2.finance

import android.content.Context
import com.masterchief.v2.ai.ToolSpec
import com.masterchief.v2.docs.ShownPhotos
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Money, markets and the Solana wallet, as tools for Cortana and Master Chief. */
object FinanceTools {

    private fun schema(vararg props: Triple<String, String, String>, required: List<String> = emptyList()) = buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject {
            props.forEach { (n, t, d) -> put(n, buildJsonObject { put("type", t); put("description", d) }) }
        })
        if (required.isNotEmpty()) put("required", buildJsonArray { required.forEach { add(JsonPrimitive(it)) } })
    }

    val specs = listOf(
        ToolSpec(
            "spending_summary",
            "The user's money from their bank alert texts/notifications: totals out and in, by category, top payees, biggest payments, " +
                "change vs the period before, latest balance and budgets. Use for 'how much did I spend…', 'where is my money going'.",
            schema(
                Triple("period", "string", "this week, last week, this month (default), last month, this year, today, or 'N days'"),
                Triple("category", "string", "Only this category or payee (optional)"),
            ), "money"
        ),
        ToolSpec(
            "find_transactions",
            "Search transactions from bank alerts by payee/description, category, direction and size.",
            schema(
                Triple("query", "string", "Payee or description text"),
                Triple("category", "string", "Category, e.g. Transport, Food & drink"),
                Triple("days", "integer", "How far back (default 60)"),
                Triple("direction", "string", "out (spent) or in (received)"),
                Triple("min_amount", "number", "Only at least this much"),
            ), "money"
        ),
        ToolSpec(
            "set_budget",
            "Set a monthly budget for a spending category (or Total). 0 removes it. Alerts fire at 80% and 100%.",
            schema(
                Triple("category", "string", "Category name or Total"),
                Triple("amount", "number", "Monthly limit"),
                Triple("currency", "string", "Currency code, e.g. NGN (default: the user's usual)"),
                required = listOf("category", "amount"),
            ), "money"
        ),
        ToolSpec("subscriptions", "Repeating payments found in the bank alerts (subscriptions, regular bills) with monthly total.", schema(), "money"),
        ToolSpec(
            "recategorize",
            "Fix the category of a payee (and remember it for the future).",
            schema(Triple("payee", "string", "The payee as shown"), Triple("category", "string", "The right category"), required = listOf("payee", "category")), "money"
        ),
        ToolSpec(
            "scan_bank_alerts",
            "Read bank alert texts from the SMS inbox into the money records (automatic every 6 hours; use when records look empty).",
            schema(Triple("days", "integer", "How far back to scan (default: since last scan, first time 120)")), "money"
        ),
        ToolSpec("money_review", "Write the user's money review for the last 7 days now (same as the Sunday review).", schema(), "money"),
        ToolSpec(
            "crypto_price",
            "Live crypto price with 1h/24h/7d change, ranges, volume, market cap and distance from all-time high. Default Solana.",
            schema(Triple("coin", "string", "Name or ticker, e.g. SOL, bitcoin, JUP")), "markets"
        ),
        ToolSpec(
            "crypto_chart",
            "Show a price chart picture in the chat and summarise the trend.",
            schema(Triple("coin", "string", "Name or ticker (default SOL)"), Triple("range", "string", "1D, 7D (default), 30D, 90D or 1Y")), "markets"
        ),
        ToolSpec(
            "set_price_alert",
            "Alert the user (notification, checked every 15 min) when a coin goes above/below a price, moves by a % in 1h or 24h, " +
                "or trades at unusual volume.",
            schema(
                Triple("coin", "string", "Name or ticker (default SOL)"),
                Triple("type", "string", "above, below, move (percent) or volume (× the weekly average, e.g. 2)"),
                Triple("value", "number", "Price in USD, percent, or volume multiple"),
                Triple("window", "string", "For move: 1h or 24h (default 24h)"),
                Triple("repeat", "boolean", "Keep the alert after it fires"),
                required = listOf("type", "value"),
            ), "markets"
        ),
        ToolSpec("list_price_alerts", "The user's price alerts.", schema(), "markets"),
        ToolSpec(
            "cancel_price_alert",
            "Cancel price alerts by number (#3), coin ticker, or 'all'.",
            schema(Triple("which", "string", "#id, ticker or all"), required = listOf("which")), "markets"
        ),
        ToolSpec(
            "crypto_news",
            "Latest crypto headlines (CoinDesk, Cointelegraph, Decrypt), optionally about one coin.",
            schema(Triple("coin", "string", "Name or ticker (optional)")), "markets"
        ),
        ToolSpec(
            "watchlist",
            "Add or remove a coin from the watchlist (shown in Systems → Finance, used for news warnings).",
            schema(Triple("coin", "string", "Name or ticker"), Triple("remove", "boolean", "Remove instead of add"), required = listOf("coin")), "markets"
        ),
        ToolSpec(
            "watch_wallet",
            "Watch a Solana wallet by its public address (watch-only: balances, tokens, value, activity; alerts when the balance changes). " +
                "Never ask for or accept a recovery phrase or private key.",
            schema(Triple("address", "string", "The public Solana address"), Triple("label", "string", "A name, e.g. Phantom"), required = listOf("address")), "wallet"
        ),
        ToolSpec("unwatch_wallet", "Stop watching a wallet (by label or address).", schema(Triple("which", "string", "Label or address"), required = listOf("which")), "wallet"),
        ToolSpec(
            "wallet_balance",
            "Balances, token values and recent activity of watched Solana wallets (or one address).",
            schema(Triple("address", "string", "Optional: one address")), "wallet"
        ),
        ToolSpec(
            "set_holding",
            "Record coins the user holds elsewhere (exchange, another wallet) so advice and portfolio value include them. 0 removes.",
            schema(
                Triple("coin", "string", "Name or ticker"),
                Triple("amount", "number", "How many coins"),
                Triple("where", "string", "e.g. Binance, Bybit, Ledger"),
                required = listOf("coin", "amount"),
            ), "wallet"
        ),
        ToolSpec(
            "portfolio",
            "The user's whole crypto portfolio: watched wallets + recorded holdings, live value, 24h change and allocation. Use before giving investment advice.",
            schema(), "wallet"
        ),
    )

    private val names = specs.map { it.name }.toSet()
    fun handles(name: String) = name in names

    private fun str(a: JsonObject, k: String) = (a[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    private fun int(a: JsonObject, k: String) = (a[k] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }
    private fun num(a: JsonObject, k: String) = (a[k] as? JsonPrimitive)?.let { it.doubleOrNull ?: it.contentOrNull?.replace(",", "")?.toDoubleOrNull() }
    private fun bool(a: JsonObject, k: String) = (a[k] as? JsonPrimitive)?.let { it.booleanOrNull ?: (it.contentOrNull == "true") } ?: false

    private suspend fun coin(c: Context, a: JsonObject): Market.Coin? = Market.resolve(c, str(a, "coin") ?: "SOL")

    suspend fun run(c: Context, name: String, a: JsonObject): String = when (name) {
        "spending_summary" -> Ledger.summary(c, str(a, "period"), str(a, "category"))
        "find_transactions" -> Ledger.find(
            c, str(a, "query"), str(a, "category"), int(a, "days") ?: 60,
            when (str(a, "direction")?.lowercase()) { "out", "spent", "debit" -> true; "in", "received", "credit" -> false; else -> null },
            num(a, "min_amount"),
        )
        "set_budget" -> Budgets.set(c, str(a, "category") ?: "Total", num(a, "amount") ?: 0.0, str(a, "currency")?.uppercase())
        "subscriptions" -> Ledger.subscriptionsText(c)
        "recategorize" -> Ledger.recategorize(c, str(a, "payee") ?: "", str(a, "category") ?: "")
        "scan_bank_alerts" -> Ledger.scanSms(c, int(a, "days"))
        "money_review" -> MoneyWatch.weekly(c, deliver = false)
        "crypto_price" -> coin(c, a)?.let { Market.describe(c, it) } ?: "I couldn't find that coin."
        "crypto_chart" -> {
            val co = coin(c, a)
            if (co == null) "I couldn't find that coin." else {
                val r = (str(a, "range") ?: "7D").uppercase()
                val days = when { r.startsWith("1D") || r.contains("24") || r.contains("DAY") && !r.contains("7") -> 1; r.startsWith("30") || r.contains("M") && !r.contains("3") -> 30; r.startsWith("90") || r.startsWith("3M") -> 90; r.contains("Y") || r.startsWith("365") -> 365; else -> 7 }
                val label = when (days) { 1 -> "24 hours"; 7 -> "7 days"; 30 -> "30 days"; 90 -> "90 days"; else -> "1 year" }
                val pts = Market.chart(co, days)
                if (pts.size < 2) "Couldn't load the ${co.symbol} chart right now." else {
                    ChartImage.render(c, co, pts, label)?.let { ShownPhotos.add(listOf(it)) }
                    val first = pts.first().second; val last = pts.last().second
                    val hi = pts.maxBy { it.second }; val lo = pts.minBy { it.second }
                    val fmt = java.text.SimpleDateFormat(if (days == 1) "HH:mm" else "d MMM", java.util.Locale.getDefault())
                    "Chart shown in the chat. ${co.symbol} over $label: ${Market.usd(first)} → ${Market.usd(last)} (${Market.pct((last - first) / first * 100)}). " +
                        "High ${Market.usd(hi.second)} (${fmt.format(java.util.Date(hi.first))}), low ${Market.usd(lo.second)} (${fmt.format(java.util.Date(lo.first))})."
                }
            }
        }
        "set_price_alert" -> coin(c, a)?.let {
            PriceAlerts.add(c, it, str(a, "type") ?: "", num(a, "value") ?: 0.0, str(a, "window"), bool(a, "repeat"))
        } ?: "I couldn't find that coin."
        "list_price_alerts" -> PriceAlerts.list(c)
        "cancel_price_alert" -> PriceAlerts.cancel(c, str(a, "which") ?: "")
        "crypto_news" -> Market.newsText(c, str(a, "coin")?.let { Market.resolve(c, it) })
        "watchlist" -> coin(c, a)?.let { Market.setWatch(c, it, !bool(a, "remove")) } ?: "I couldn't find that coin."
        "watch_wallet" -> SolWallet.watch(c, str(a, "address") ?: "", str(a, "label"))
        "unwatch_wallet" -> SolWallet.unwatch(c, str(a, "which") ?: "")
        "wallet_balance" -> SolWallet.report(c, str(a, "address"))
        "set_holding" -> coin(c, a)?.let { Holdings.set(c, it, num(a, "amount") ?: 0.0, str(a, "where")) } ?: "I couldn't find that coin."
        "portfolio" -> Portfolio.text(c)
        else -> "Unknown finance tool $name"
    }
}

/** Everything the user holds, valued live. */
object Portfolio {

    data class Line(val symbol: String, val amount: Double, val usd: Double, val ch24h: Double?, val where: String)

    suspend fun lines(c: Context): List<Line> {
        val out = mutableListOf<Line>()
        val held = Holdings.all(c)
        val quotes = Market.quotes(c, (held.map { Market.coinById(c, it.coinId) } + Market.SOL).distinctBy { it.id })
        held.forEach { h ->
            val q = quotes[h.coinId]
            out += Line(h.symbol, h.amount, (q?.price ?: 0.0) * h.amount, q?.ch24h, h.where.ifBlank { "recorded" })
        }
        SolWallet.watched(c).forEach { w ->
            runCatching { SolWallet.holdings(c, w.address, lookups = 3) }.getOrNull()?.forEach { x ->
                if ((x.usd ?: 0.0) >= 0.5) out += Line(x.symbol, x.amount, x.usd ?: 0.0, if (x.symbol == "SOL") quotes["solana"]?.ch24h else null, w.label)
            }
        }
        return out.sortedByDescending { it.usd }
    }

    suspend fun text(c: Context): String {
        val l = lines(c)
        if (l.isEmpty()) return "No holdings recorded and no wallet watched. Ask the user what they hold (set_holding) or for a public Solana address (watch_wallet)."
        val total = l.sumOf { it.usd }
        val change = l.sumOf { line -> line.ch24h?.let { line.usd - line.usd / (1 + it / 100) } ?: 0.0 }
        val sb = StringBuilder("PORTFOLIO ≈ ${Market.usd(total)}")
        Market.local(c, total)?.let { sb.append(" ≈ $it") }
        sb.append(" · 24h ${if (change >= 0) "+" else "−"}${Market.usd(kotlin.math.abs(change))}\n")
        l.groupBy { it.symbol }.map { (sym, v) -> Triple(sym, v.sumOf { it.amount }, v.sumOf { it.usd }) to v }
            .sortedByDescending { it.first.third }.forEach { (t, v) ->
                val (sym, amt, usd) = t
                sb.append("  $sym ${"%,.4f".format(amt).trimEnd('0').trimEnd('.')} ≈ ${Market.usd(usd)} (${"%.0f".format(usd / total * 100)}%)" +
                    " — ${v.joinToString { it.where }}${v.first().ch24h?.let { " · 24h ${Market.pct(it)}" } ?: ""}\n")
            }
        val stable = l.filter { it.symbol in setOf("USDC", "USDT") }.sumOf { it.usd }
        sb.append("Stablecoins: ${"%.0f".format(stable / total * 100)}% · largest position: ${l.groupBy { it.symbol }.maxBy { e -> e.value.sumOf { it.usd } }.key}")
        return sb.toString()
    }
}
