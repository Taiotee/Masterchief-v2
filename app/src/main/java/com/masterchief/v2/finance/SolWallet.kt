package com.masterchief.v2.finance

import android.content.Context
import com.masterchief.v2.ai.Http
import com.masterchief.v2.sound.Sfx
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * Watch-only Solana wallets: balances, tokens, their value and recent activity, read from the public
 * blockchain by address. No keys are held and nothing can be signed or sent from here.
 */
object SolWallet {

    private const val RPC = "https://api.mainnet-beta.solana.com"
    private const val TOKEN = "TokenkegQfeZyiNwAJbNbGKPFXCWuBvf9Ss623VQ5DA"
    private const val TOKEN22 = "TokenzQdBNbLqP5VEhdkAS6EPFLC1PHnBqCXEpPxuEb"
    private const val PREFS = "markets"

    private val knownMints = mapOf(
        "EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v" to "USDC",
        "Es9vMFrzaCERmJfrF4H2FYD4KCoNkY11McCe8BenwNYB" to "USDT",
        "JUPyiwrYJFskUPiHa7hkeR8VUtAeFoSYbKedZNsDvCN" to "JUP",
        "DezXAZ8z7PnrnRJjz3wXBoRgixCa6xjnB7YaB1pPB263" to "BONK",
        "EKpQGSJtjMFqKZ9KQanSqYXRcF8fBopzLHYxdM65zcjm" to "WIF",
        "jtojtomepa8beP8AuQc6eXt5FriJwfFMwQx2v2f9mCL" to "JTO",
        "HZ1JovNiVvGrGNiiYvEozEVgZ58xaU3RKwX8eACQBCt3" to "PYTH",
        "4k3Dyjzvzp8eMZWUXbBCjEvwSkkk59S5iCNLY3QrkX6R" to "RAY",
        "mSoLzYCxHdYgdzU16g5QSh3i5K3z3KZK7ytfqcJm7So" to "mSOL",
        "J1toso1uCk3RLmjorhTtrVwY9HJ7X8V9yYac6Y7kGCPn" to "JitoSOL",
        "bSo13r4TkiE4KumL71LsHTPpL2euBYLFx6h9HP3piy1" to "bSOL",
        "orcaEKTdK7LKz57vaAYr9QeNsVEPfiu6QeMU1kektZE" to "ORCA",
        "So11111111111111111111111111111111111111112" to "wSOL",
    )

    // ---------------------------------------------------------------- addresses

    private const val ALPHABET = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"

    private fun base58(s: String): ByteArray? {
        var n = BigInteger.ZERO
        for (ch in s) {
            val i = ALPHABET.indexOf(ch)
            if (i < 0) return null
            n = n.multiply(BigInteger.valueOf(58)).add(BigInteger.valueOf(i.toLong()))
        }
        val bytes = n.toByteArray().let { if (it.size > 1 && it[0] == 0.toByte()) it.copyOfRange(1, it.size) else it }
        val zeros = s.takeWhile { it == '1' }.length
        return ByteArray(zeros) + (if (n == BigInteger.ZERO) ByteArray(0) else bytes)
    }

    /** A real Solana address is base58 that decodes to 32 bytes. */
    fun valid(address: String) = address.trim().length in 32..44 && base58(address.trim())?.size == 32

    fun short(a: String) = if (a.length > 10) a.take(4) + "…" + a.takeLast(4) else a

    // ---------------------------------------------------------------- watched wallets

    data class Watched(val address: String, val label: String, val lastLamports: Long)

    fun watched(c: Context): List<Watched> = runCatching {
        val a = JSONArray(c.getSharedPreferences(PREFS, 0).getString("wallets", "[]"))
        (0 until a.length()).map { i -> a.getJSONObject(i).let { Watched(it.getString("a"), it.optString("l"), it.optLong("last", -1)) } }
    }.getOrDefault(emptyList())

    private fun save(c: Context, list: List<Watched>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("a", it.address).put("l", it.label).put("last", it.lastLamports)) }
        c.getSharedPreferences(PREFS, 0).edit().putString("wallets", a.toString()).apply()
    }

    suspend fun watch(c: Context, address: String, label: String?): String {
        val a = address.trim()
        if (!valid(a)) return "That isn't a valid Solana address (it should be 32–44 letters and numbers, like 7xKX…pQ9z). Check it and try again."
        val lamports = runCatching { balance(a) }.getOrElse { return "Couldn't reach the Solana network to check that address: ${it.message}" }
        save(c, watched(c).filterNot { it.address == a } + Watched(a, label?.trim().orEmpty().ifEmpty { "Wallet ${watched(c).size + 1}" }, lamports))
        Market.setWatch(c, Market.SOL, true)
        FinanceWorker.schedule(c)
        runCatching { com.masterchief.v2.extras.Medals.award(c, "watchkeeper") }
        return "Watching ${short(a)} (watch-only — no keys, nothing can be sent from it). It holds ${sol(lamports)} SOL. " +
            "I'll tell you when its balance changes.\n\n" + report(c, a)
    }

    fun unwatch(c: Context, which: String): String {
        val list = watched(c)
        val keep = list.filterNot { it.address == which.trim() || it.label.equals(which.trim(), true) || short(it.address) == which.trim() }
        save(c, keep)
        return if (keep.size == list.size) "No watched wallet matches “$which”." else "Stopped watching it."
    }

    // ---------------------------------------------------------------- chain reads

    private suspend fun rpc(method: String, params: JsonArray): JsonElement {
        val body = buildJsonObject { put("jsonrpc", "2.0"); put("id", 1); put("method", method); put("params", params) }
        val r = Http.post(RPC, body).jsonObject
        r["error"]?.let { throw IllegalStateException((it as? JsonObject)?.get("message")?.let { m -> (m as JsonPrimitive).contentOrNull } ?: "RPC error") }
        return r["result"] ?: throw IllegalStateException("No result")
    }

    suspend fun balance(address: String): Long =
        (rpc("getBalance", buildJsonArray { add(JsonPrimitive(address)) }).jsonObject["value"] as JsonPrimitive).longOrNull ?: 0L

    private fun sol(lamports: Long) = "%,.4f".format(lamports / 1e9).trimEnd('0').trimEnd('.').ifEmpty { "0" }

    data class TokenBal(val mint: String, val amount: Double)

    suspend fun tokens(address: String): List<TokenBal> = listOf(TOKEN, TOKEN22).flatMap { program ->
        runCatching {
            rpc("getTokenAccountsByOwner", buildJsonArray {
                add(JsonPrimitive(address))
                add(buildJsonObject { put("programId", program) })
                add(buildJsonObject { put("encoding", "jsonParsed") })
            }).jsonObject["value"]!!.jsonArray.mapNotNull { acc ->
                val info = acc.jsonObject["account"]?.jsonObject?.get("data")?.jsonObject?.get("parsed")?.jsonObject?.get("info")?.jsonObject ?: return@mapNotNull null
                val mint = (info["mint"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                val amt = (info["tokenAmount"]?.jsonObject?.get("uiAmount") as? JsonPrimitive)?.doubleOrNull ?: 0.0
                if (amt > 0) TokenBal(mint, amt) else null
            }
        }.getOrDefault(emptyList())
    }.groupBy { it.mint }.map { (m, l) -> TokenBal(m, l.sumOf { it.amount }) }

    private fun names(c: Context): JSONObject = JSONObject(c.getSharedPreferences(PREFS, 0).getString("mint_names", "{}") ?: "{}")

    /** Symbol for a token mint: built-in list, then a cached CoinGecko lookup. */
    private suspend fun symbol(c: Context, mint: String, allowLookup: Boolean): String {
        knownMints[mint]?.let { return it }
        names(c).optString(mint).takeIf { it.isNotBlank() }?.let { return it }
        if (!allowLookup) return short(mint)
        val sym = runCatching {
            (Http.get("https://api.coingecko.com/api/v3/coins/solana/contract/$mint", mapOf("Accept" to "application/json")).jsonObject["symbol"] as? JsonPrimitive)
                ?.contentOrNull?.uppercase()
        }.getOrNull() ?: return short(mint)
        c.getSharedPreferences(PREFS, 0).edit().putString("mint_names", names(c).put(mint, sym).toString()).apply()
        return sym
    }

    /** USD prices for token mints (CoinGecko), with stablecoins at $1. */
    private suspend fun tokenPrices(mints: List<String>): Map<String, Double> {
        if (mints.isEmpty()) return emptyMap()
        val out = mutableMapOf<String, Double>()
        mints.filter { knownMints[it] == "USDC" || knownMints[it] == "USDT" }.forEach { out[it] = 1.0 }
        runCatching {
            val o = Http.get(
                "https://api.coingecko.com/api/v3/simple/token_price/solana?contract_addresses=${mints.take(40).joinToString(",")}&vs_currencies=usd",
                mapOf("Accept" to "application/json")
            ).jsonObject
            mints.forEach { m ->
                val e = o.entries.firstOrNull { it.key.equals(m, true) }?.value?.jsonObject
                (e?.get("usd") as? JsonPrimitive)?.doubleOrNull?.let { out[m] = it }
            }
        }
        return out
    }

    data class Holding(val symbol: String, val amount: Double, val usd: Double?)

    /** SOL and tokens in a wallet with their dollar value, biggest first. */
    suspend fun holdings(c: Context, address: String, lookups: Int = 6): List<Holding> {
        val lamports = balance(address)
        val solPrice = Market.quote(c, Market.SOL)?.price
        val toks = tokens(address)
        val prices = tokenPrices(toks.map { it.mint })
        var budget = lookups
        val list = mutableListOf(Holding("SOL", lamports / 1e9, solPrice?.let { it * lamports / 1e9 }))
        toks.sortedByDescending { prices[it.mint]?.times(it.amount) ?: 0.0 }.forEach { t ->
            val sym = symbol(c, t.mint, allowLookup = budget-- > 0)
            list += Holding(sym, t.amount, prices[t.mint]?.let { it * t.amount })
        }
        return list.sortedByDescending { it.usd ?: -1.0 }
    }

    /** Recent transactions with what changed for this wallet. */
    suspend fun activity(c: Context, address: String, limit: Int = 6): List<String> {
        val sigs = runCatching {
            rpc("getSignaturesForAddress", buildJsonArray { add(JsonPrimitive(address)); add(buildJsonObject { put("limit", limit) }) }).jsonArray
        }.getOrNull() ?: return emptyList()
        val fmt = SimpleDateFormat("d MMM HH:mm", Locale.getDefault())
        return sigs.mapNotNull { s ->
            val o = s.jsonObject
            val sig = (o["signature"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val time = (o["blockTime"] as? JsonPrimitive)?.longOrNull?.let { fmt.format(Date(it * 1000)) } ?: "?"
            val failed = o["err"] != null && o["err"].toString() != "null"
            val change = runCatching { changeIn(c, sig, address) }.getOrNull().orEmpty()
            "$time · ${if (failed) "FAILED · " else ""}${change.ifEmpty { "activity" }} · ${short(sig)}"
        }
    }

    private suspend fun changeIn(c: Context, sig: String, owner: String): String {
        val tx = rpc("getTransaction", buildJsonArray {
            add(JsonPrimitive(sig))
            add(buildJsonObject { put("encoding", "jsonParsed"); put("maxSupportedTransactionVersion", 0) })
        }).jsonObject
        val meta = tx["meta"]?.jsonObject ?: return ""
        val keys = tx["transaction"]?.jsonObject?.get("message")?.jsonObject?.get("accountKeys")?.jsonArray ?: return ""
        val idx = keys.indexOfFirst { k -> ((k as? JsonObject)?.get("pubkey") as? JsonPrimitive)?.contentOrNull == owner || (k as? JsonPrimitive)?.contentOrNull == owner }
        val parts = mutableListOf<String>()
        if (idx >= 0) {
            val pre = (meta["preBalances"]?.jsonArray?.getOrNull(idx) as? JsonPrimitive)?.longOrNull ?: 0
            val post = (meta["postBalances"]?.jsonArray?.getOrNull(idx) as? JsonPrimitive)?.longOrNull ?: 0
            val d = (post - pre) / 1e9
            if (abs(d) >= 0.0001) parts += (if (d > 0) "+" else "−") + "%,.4f".format(abs(d)).trimEnd('0').trimEnd('.') + " SOL"
        }
        fun tokenMap(key: String): Map<String, Double> = meta[key]?.jsonArray.orEmpty().mapNotNull { e ->
            val o = e.jsonObject
            if ((o["owner"] as? JsonPrimitive)?.contentOrNull != owner) return@mapNotNull null
            val mint = (o["mint"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            mint to ((o["uiTokenAmount"]?.jsonObject?.get("uiAmount") as? JsonPrimitive)?.doubleOrNull ?: 0.0)
        }.toMap()
        val pre = tokenMap("preTokenBalances")
        val post = tokenMap("postTokenBalances")
        (pre.keys + post.keys).forEach { m ->
            val d = (post[m] ?: 0.0) - (pre[m] ?: 0.0)
            if (abs(d) > 0) parts += (if (d > 0) "+" else "−") + "%,.4f".format(abs(d)).trimEnd('0').trimEnd('.') + " " + symbol(c, m, false)
        }
        return parts.joinToString(", ")
    }

    suspend fun report(c: Context, address: String?): String {
        val list = if (address.isNullOrBlank()) watched(c).map { it.address } else listOf(address.trim())
        if (list.isEmpty()) return "No wallet is being watched. Give me a Solana address to watch (watch-only — I never hold keys)."
        val usdTo = Market.usdTo(c)
        val fiat = Market.fiat(c).uppercase()
        val parts = mutableListOf<String>()
        for (a in list) parts += run part@{
            if (!valid(a)) return@part "${short(a)}: not a valid Solana address."
            val label = watched(c).firstOrNull { it.address == a }?.label?.let { "$it " } ?: ""
            runCatching {
                val h = holdings(c, a)
                val total = h.sumOf { it.usd ?: 0.0 }
                val sb = StringBuilder("WALLET $label(${short(a)}) — watch-only\nTotal ≈ ${Market.usd(total)}")
                if (fiat != "USD") sb.append(" ≈ ${Ledger.money(total * usdTo, fiat)}")
                sb.append('\n')
                h.take(15).forEach { x ->
                    sb.append("  ${x.symbol}: ${"%,.4f".format(x.amount).trimEnd('0').trimEnd('.')}${x.usd?.let { " ≈ ${Market.usd(it)}" } ?: " (no price)"}\n")
                }
                if (h.size > 15) sb.append("  …and ${h.size - 15} more tokens (mostly dust)\n")
                val act = activity(c, a, 5)
                if (act.isNotEmpty()) sb.append("Recent activity:\n").append(act.joinToString("\n") { "  $it" })
                sb.toString().trim()
            }.getOrElse { "WALLET ${short(a)}: couldn't read it right now (${it.message})." }
        }
        return parts.joinToString("\n\n")
    }

    /** Background: tell the user when a watched wallet's SOL balance changes. */
    suspend fun check(c: Context) {
        val list = watched(c)
        if (list.isEmpty()) return
        val updated = list.map { w ->
            val now = runCatching { balance(w.address) }.getOrNull() ?: return@map w
            if (w.lastLamports >= 0 && now != w.lastLamports) {
                val d = (now - w.lastLamports) / 1e9
                val up = d > 0
                MoneyWatch.notify(
                    c, "${if (up) "▲" else "▼"} ${w.label}: ${if (up) "+" else "−"}${"%,.4f".format(abs(d)).trimEnd('0').trimEnd('.')} SOL",
                    "Balance now ${sol(now)} SOL. ${if (up) "Funds arrived." else "Funds left this wallet — if that wasn't you, act now."}",
                    49000 + (w.address.hashCode() and 0xFF), if (up) Sfx.MARKET_UP else Sfx.MARKET_DOWN,
                    ask = "Show me the latest activity on my ${w.label} wallet.",
                    channel = "wallet", channelName = "Wallet activity",
                )
            }
            w.copy(lastLamports = now)
        }
        save(c, updated)
    }
}
