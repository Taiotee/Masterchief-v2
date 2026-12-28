package com.masterchief.v2.finance

import android.content.Context
import android.provider.Telephony
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.ai.ChatMessage
import com.masterchief.v2.ai.Role
import com.masterchief.v2.phone.Capability
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Currency
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * The user's money, read from bank alert texts and banking-app notifications (never bank logins).
 * Parsing happens on the phone; only merchant names are ever sent to the AI to sort the unknown ones.
 */
object Ledger {

    data class Tx(
        val id: String,
        val time: Long,
        val out: Boolean,
        val amount: Double,
        val currency: String,
        val balance: Double?,
        val merchant: String,
        val desc: String,
        val category: String,
        val source: String,
    )

    // ---------------------------------------------------------------- parsing

    private const val CUR = "(NGN|N(?=\\d)|₦|USD|US\\$|\\$|GBP|£|EUR|€|KES|KSH|GHS|GH₵|ZAR|INR|₹|CAD|AUD|UGX|TZS|XOF|RWF)"
    private val amountRe = Regex("$CUR\\s?([0-9][0-9,]*(?:\\.[0-9]{1,2})?)|([0-9][0-9,]*\\.[0-9]{2})\\s?(NGN|USD|GBP|EUR|KES|GHS|ZAR|INR)\\b", RegexOption.IGNORE_CASE)
    private val balRe = Regex("(?:avail(?:able)?\\.?\\s*bal(?:ance)?|a/?bal|bal(?:ance)?|ledger bal(?:ance)?)\\s*[:.=]?\\s*$CUR?\\s?(-?[0-9][0-9,]*(?:\\.[0-9]{1,2})?)", RegexOption.IGNORE_CASE)
    private val debitRe = Regex("\\b(debit|debited|dr|spent|sent|paid|payment|purchase|withdrawal|withdrawn|charged|transfer to|trf to|pos|deducted|outflow)\\b", RegexOption.IGNORE_CASE)
    private val creditRe = Regex("\\b(credit|credited|cr|received|deposit|deposited|refund|refunded|reversal|reversed|inflow|transfer from|trf from|salary)\\b", RegexOption.IGNORE_CASE)
    private val txHint = Regex("\\b(acct|a/c|account|acc|bal|balance|card|txn|transaction|transfer|trf|pos|desc|narration|ref|debit|credit)\\b", RegexOption.IGNORE_CASE)
    private val notTx = Regex(
        "\\b(otp|one[- ]time|verification code|do not share|don't share|token is|password|win|won|promo|offer|apply now|loan up to|qualif|" +
            "get up to|click|dial \\*|congratulations|reward points|cashback up to|request(ed)? (money|payment)|will be debited|due (on|by)|failed|declined|unsuccessful)\\b",
        RegexOption.IGNORE_CASE
    )
    private val descRe = Regex("(?:des(?:c(?:ription)?)?|narration|details|remarks?|purpose|memo)\\s*[:.]\\s*(.+?)(?=\\s*(?:\\n|avail|a/?bal|bal(?:ance)?\\s*[:.]|date\\s*[:.]|time\\s*[:.]|ref\\s*[:.]|$))", RegexOption.IGNORE_CASE)
    private val partyRe = Regex("\\b(?:at|to|from|by)\\s+([A-Za-z0-9][A-Za-z0-9&'.\\-/ ]{1,40}?)(?=\\s+(?:on|with|was|via|ref|using|has|is|for|at)\\b|[.,;\\n]|$)")
    private val forRe = Regex("\\bfor\\s+([A-Za-z][A-Za-z0-9&' ]{2,30}?)(?=[.,;\\n]|\\s+(?:on|at|via|ref)\\b|$)")
    private val atPlace = Regex("\\bat\\s+[A-Za-z0-9]")
    private val bankSenders = Regex(
        "gtb|guaranty|access|uba|zenith|first ?bank|firstbank|fbn|fidelity|fcmb|sterling|stanbic|union|ecobank|wema|alat|kuda|opay|palmpay|moniepoint|" +
            "providus|polaris|keystone|jaiz|heritage|unity|globus|titan|taj|lotus|vfd|carbon|fairmoney|paystack|flutterwave|chipper|monzo|revolut|" +
            "barclays|hsbc|lloyds|natwest|santander|chase|wells|citi|capital ?one|amex|starling|wise|mpesa|m-pesa|mtn ?momo|bank|pay|wallet|money",
        RegexOption.IGNORE_CASE
    )

    private fun num(s: String) = s.replace(",", "").toDoubleOrNull()

    private fun currencyCode(sym: String?): String = when (sym?.uppercase()?.trim()) {
        null, "" -> defaultCurrency()
        "N", "₦", "NGN" -> "NGN"
        "$", "US$", "USD" -> "USD"
        "£", "GBP" -> "GBP"
        "€", "EUR" -> "EUR"
        "KES", "KSH" -> "KES"
        "GHS", "GH₵" -> "GHS"
        "₹", "INR" -> "INR"
        else -> sym.uppercase().trim()
    }

    fun defaultCurrency(): String = runCatching { Currency.getInstance(Locale.getDefault()).currencyCode }.getOrNull() ?: "USD"

    /** Reads one alert. Returns null for anything that isn't a completed transaction (OTPs, promos, reminders…). */
    fun parse(sender: String, body: String, time: Long, source: String): Tx? {
        val text = body.replace('\r', '\n')
        if (notTx.containsMatchIn(text)) return null
        val bankish = bankSenders.containsMatchIn(sender) || txHint.containsMatchIn(text)
        if (!bankish) return null
        // Direction: the earliest explicit word wins ("Credit Alert … Desc: transfer to…" is a credit).
        val d = debitRe.find(text)
        val c = creditRe.find(text)
        val out = when {
            d == null && c == null -> if (atPlace.containsMatchIn(text)) true else return null // "£4.50 at Pret"
            d == null -> false
            c == null -> true
            else -> d.range.first <= c.range.first
        }
        // The amount: the first currency amount that isn't the balance.
        val balMatch = balRe.find(text)
        val amt = amountRe.findAll(text).firstOrNull { m -> balMatch == null || m.range.first !in balMatch.range } ?: return null
        val (sym, value) = if (amt.groupValues[2].isNotEmpty()) amt.groupValues[1] to amt.groupValues[2] else amt.groupValues[4] to amt.groupValues[3]
        val amount = num(value)?.takeIf { it > 0 } ?: return null
        val balance = balMatch?.groupValues?.get(2)?.let { num(it) }
        val desc = descRe.find(text)?.groupValues?.get(1)?.trim()?.take(80)
            ?: partyRe.find(text)?.groupValues?.get(1)?.trim()?.take(60)
            ?: forRe.find(text)?.groupValues?.get(1)?.trim()?.take(40) ?: ""
        val merchant = cleanMerchant(desc).ifBlank { sender.take(30) }
        val id = Integer.toHexString((sender + "|" + body).hashCode()) + "-" + (time / 60_000L)
        val category = categorize(merchant + " " + desc + " " + text.take(160), out)
        return Tx(id, time, out, amount, currencyCode(sym), balance, merchant, desc, category, source)
    }

    private fun cleanMerchant(raw: String): String {
        var m = raw.replace(Regex("(?i)\\b(pos|web|online|card)\\s*(purchase|payment|trxn|txn|transaction)?\\b|@|\\b(ref|rrn|stan|tid)[:#]?\\s*\\w+"), " ")
        m = m.replace(Regex("\\b\\d{5,}\\b"), " ").replace(Regex("[/|_*]+"), " ").replace(Regex("\\s+"), " ").trim(' ', '-', '.', ':')
        return m.split(' ').filter { it.isNotBlank() }.take(5).joinToString(" ") { w ->
            if (w.length <= 3 && w.all { it.isUpperCase() }) w else w.lowercase().replaceFirstChar { it.uppercase() }
        }.take(40)
    }

    // ---------------------------------------------------------------- categories

    val categories = listOf(
        "Food & drink", "Groceries", "Transport", "Airtime & data", "Bills & utilities", "Subscriptions", "Shopping",
        "Transfers out", "Cash", "Bank charges", "Betting", "Crypto & investing", "Health", "Education", "Family & gifts", "Other",
        "Income", "Transfers in", "Refunds",
    )

    private val rules = listOf(
        "Bank charges" to "charge|\\bfees?\\b|vat\\b|stamp duty|sms alert|maintenance|commission|levy|\\bcot\\b|card maint|alert fee",
        "Betting" to "bet9ja|sportybet|betking|nairabet|1xbet|bet365|merrybet|msport|betway|bangbet|paripesa|betano",
        "Crypto & investing" to "binance|bybit|quidax|luno|roqqu|bitget|kucoin|coinbase|kraken|risevest|bamboo|trove|chaka|cowrywise|piggyvest|invest|stock|crypto|usdt",
        "Airtime & data" to "airtime|\\bdata\\b|\\bmtn\\b|airtel|\\bglo\\b|9mobile|vtu|recharge|bundle|top ?up",
        "Bills & utilities" to "council tax|british gas|octopus|\\bedf\\b|e\\.?on\\b|ovo energy|scottish ?power|vodafone|\\bo2\\b|\\bee ?(?:ltd|limited|mobile)\\b|h3g|three mobile|giffgaff|virgin media|\\bsky\\b|talktalk|tv licen|insurance|electric|ikedc|ekedc|aedc|phed|kedco|eedc|ibedc|disco|prepaid meter|dstv|gotv|startimes|multichoice|water|internet|spectranet|smile|starlink|\\brent\\b|lawma|waste|council|utility",
        "Subscriptions" to "netflix|spotify|apple\\.com|itunes|google|youtube|prime video|amazon prime|showmax|openrouter|chatgpt|openai|anthropic|claude|icloud|microsoft|adobe|canva|patreon|subscription|audible|deezer|boomplay|x premium|linkedin",
        "Food & drink" to "mcdonald|greggs|nando|\\bcosta\\b|subway|deliveroo|just ?eat|ubereats|uber ?\\*? ?eats|wetherspoon|burger|restaurant|eatery|kitchen|chicken|kfc|domino|pizza|burger|cafe|coffee|starbucks|pret\\b|chowdeck|glovo|bolt food|jumia food|mr biggs|tantalizers|cold stone|bakery|suya|grill|lounge|bar\\b|food",
        "Groceries" to "morrison|\\basda\\b|co-?op\\b|waitrose|iceland|ocado|farmfoods|\\bm&s\\b|marks ?(?:&|and) ?spencer|costco|shoprite|spar\\b|supermarket|grocer|tesco|sainsbury|aldi|lidl|walmart|justrite|hubmart|ebeano|foodco|market",
        "Transport" to "\\btfl\\b|trainline|arriva|stagecoach|national express|\\bshell\\b|\\besso\\b|\\bbp\\b|texaco|ringgo|paybyphone|dvla|halfords|kwik|uber|bolt|indrive|lyft|fuel|petrol|filling|\\btotal\\b|mobil|oando|conoil|ardova|nnpc|\\bbus\\b|brt|train|flight|air peace|arik|ibom air|airline|toll|parking|lcc\\b|ride",
        "Shopping" to "amzn|argos|primark|\\bboots\\b|b&m|home bargains|ikea|curry|screwfix|\\bb&q\\b|superdrug|\\bnext\\b|jd sports|vinted|jumia|konga|amazon|aliexpress|temu|shein|ebay|store|mall|boutique|fashion|electronics|slot\\b",
        "Health" to "pharma|hospital|clinic|medplus|health|hmo|\\blab\\b|dental|optic",
        "Education" to "school|tuition|university|college|course|udemy|coursera|exam|waec|jamb",
        "Cash" to "\\batm\\b|withdrawal|cash",
    )

    fun categorize(text: String, out: Boolean): String {
        val t = text.lowercase()
        if (!out) return when {
            Regex("salary|payroll|wages").containsMatchIn(t) -> "Income"
            Regex("refund|reversal|reversed").containsMatchIn(t) -> "Refunds"
            else -> "Transfers in"
        }
        rules.firstOrNull { (_, re) -> Regex(re).containsMatchIn(t) }?.let { return it.first }
        if (Regex("transfer|trf|\\bnip\\b|sent to|\\bto\\s+[a-z]+ [a-z]+").containsMatchIn(t)) return "Transfers out"
        return "Other"
    }

    // ---------------------------------------------------------------- storage

    private fun file(c: Context) = File(c.filesDir, "finance/ledger.json").also { it.parentFile?.mkdirs() }
    @Volatile private var cache: MutableList<Tx>? = null

    @Synchronized fun all(c: Context): List<Tx> {
        cache?.let { return it }
        val list = runCatching {
            val a = JSONArray(file(c).readText())
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                Tx(
                    o.getString("id"), o.getLong("t"), o.getBoolean("out"), o.getDouble("amt"), o.getString("cur"),
                    if (o.has("bal")) o.getDouble("bal") else null, o.optString("m"), o.optString("d"), o.optString("cat", "Other"), o.optString("src"),
                )
            }.toMutableList()
        }.getOrDefault(mutableListOf())
        cache = list
        return list
    }

    @Synchronized private fun save(c: Context, list: List<Tx>) {
        val sorted = list.sortedByDescending { it.time }.take(4000)
        cache = sorted.toMutableList()
        val a = JSONArray()
        sorted.forEach { t ->
            a.put(JSONObject().put("id", t.id).put("t", t.time).put("out", t.out).put("amt", t.amount).put("cur", t.currency)
                .apply { t.balance?.let { put("bal", it) } }.put("m", t.merchant).put("d", t.desc).put("cat", t.category).put("src", t.source))
        }
        file(c).writeText(a.toString())
    }

    /** Adds new transactions; a bank-app notification and the SMS for the same payment count once. */
    @Synchronized fun add(c: Context, txs: List<Tx>): List<Tx> {
        val list = all(c).toMutableList()
        val ids = list.map { it.id }.toHashSet()
        val added = mutableListOf<Tx>()
        for (t in txs) {
            if (t.id in ids) continue
            val twin = list.any { o -> o.out == t.out && o.currency == t.currency && abs(o.amount - t.amount) < 0.005 &&
                abs(o.time - t.time) < 15 * 60_000L && o.source != t.source }
            if (twin) continue
            val learned = learnedCategory(c, t.merchant)
            val tx = if (learned != null && t.out && t.category == "Other") t.copy(category = learned) else t
            list += tx; ids += tx.id; added += tx
        }
        if (added.isNotEmpty()) save(c, list)
        return added
    }

    fun recategorize(c: Context, merchant: String, category: String): String {
        val cat = categories.firstOrNull { it.equals(category, true) } ?: return "Unknown category. Use one of: ${categories.joinToString()}"
        val prefs = c.getSharedPreferences(PREFS, 0)
        val map = JSONObject(prefs.getString("learned", "{}") ?: "{}")
        map.put(merchant.lowercase(), cat)
        prefs.edit().putString("learned", map.toString()).apply()
        val list = all(c).map { if (it.merchant.equals(merchant, true) || it.merchant.contains(merchant, true)) it.copy(category = cat) else it }
        val n = list.count { it.category == cat && it.merchant.contains(merchant, true) }
        save(c, list)
        return "Done — $n payment(s) to “$merchant” are now $cat, and future ones will be too."
    }

    /** The kind of a payment from a statement, the way the user has corrected it before. */
    fun kindOf(c: Context, payee: String, what: String, out: Boolean): String = (if (out) learnedCategory(c, payee) else null) ?: categorize(what, out)

    private fun learnedCategory(c: Context, merchant: String): String? = runCatching {
        JSONObject(c.getSharedPreferences(PREFS, 0).getString("learned", "{}") ?: "{}").optString(merchant.lowercase()).takeIf { it.isNotBlank() }
    }.getOrNull()

    private const val PREFS = "finance"

    // ---------------------------------------------------------------- scanning

    /** Reads bank alert texts from the SMS inbox (default: the last 120 days; then only what's new). */
    suspend fun scanSms(c: Context, days: Int? = null): String = withContext(Dispatchers.IO) {
        if (!Capability.SMS.granted(c)) return@withContext "NO ACCESS: text messages are off (Systems → Permissions & startup → Phone Access → SMS)."
        val prefs = c.getSharedPreferences(PREFS, 0)
        val since = if (days != null) System.currentTimeMillis() - days * 86_400_000L
        else prefs.getLong("sms_scanned_to", System.currentTimeMillis() - 120 * 86_400_000L)
        val found = mutableListOf<Tx>()
        var newest = since
        c.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI, arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
            "${Telephony.Sms.DATE} > ?", arrayOf(since.toString()), "${Telephony.Sms.DATE} DESC"
        )?.use { cur ->
            var n = 0
            while (cur.moveToNext() && n < 8000) {
                n++
                val addr = cur.getString(0).orEmpty()
                val body = cur.getString(1).orEmpty()
                val t = cur.getLong(2)
                newest = maxOf(newest, t)
                // Person-to-person texts come from phone numbers; banks use names or short codes.
                if (addr.count { it.isDigit() } >= 10 && !bankSenders.containsMatchIn(body.take(40))) continue
                parse(addr, body, t, "sms")?.let { found += it }
            }
        }
        val added = add(c, found)
        prefs.edit().putLong("sms_scanned_to", newest).apply()
        if (added.isNotEmpty()) sortUnknown(c)
        "Scanned bank alerts: ${found.size} transactions found, ${added.size} new. ${all(c).size} in total."
    }

    /** A banking-app notification or bank SMS as it arrives: record it and check for anything unusual. */
    fun onNotification(c: Context, pkg: String, app: String, title: String, text: String, time: Long) {
        val looksMoney = bankSenders.containsMatchIn("$pkg $app $title") || pkg.contains("mms") || pkg.contains("messag")
        if (!looksMoney) return
        val tx = parse("$app $title", "$title\n$text", time, if (pkg.contains("mms") || pkg.contains("messag")) "sms-notif" else "app") ?: return
        val added = add(c, listOf(tx))
        added.forEach { MoneyWatch.onNew(c, it) }
    }

    /** Lets the quick AI sort merchants the rules don't know (only merchant names are sent). */
    suspend fun sortUnknown(c: Context) {
        val unknown = all(c).filter { it.out && it.category == "Other" && it.merchant.length > 2 }.map { it.merchant }.distinct().take(40)
        if (unknown.size < 2) return
        val reply = runCatching {
            SpartanApp.instance.router.chat(
                Role.QUICK,
                "Sort each merchant/payee into exactly one of these categories: ${categories.filter { it !in setOf("Income", "Transfers in", "Refunds") }.joinToString()}. " +
                    "A person's name is \"Transfers out\". Reply with ONLY a JSON object mapping each name to its category.",
                listOf(ChatMessage(true, unknown.joinToString("\n"))),
            ).text
        }.getOrNull() ?: return
        val obj = runCatching { JSONObject(reply.substring(reply.indexOf('{'), reply.lastIndexOf('}') + 1)) }.getOrNull() ?: return
        val map = obj.keys().asSequence().associateWith { obj.optString(it) }
            .mapValues { (_, v) -> categories.firstOrNull { it.equals(v, true) } }.filterValues { it != null && it != "Other" }
        if (map.isEmpty()) return
        synchronized(this) {
            save(c, all(c).map { t -> if (t.out && t.category == "Other") map[t.merchant]?.let { t.copy(category = it) } ?: t else t })
        }
    }

    // ---------------------------------------------------------------- reports

    fun money(amount: Double, cur: String): String = runCatching {
        NumberFormat.getCurrencyInstance(Locale.getDefault()).apply {
            currency = Currency.getInstance(cur)
            maximumFractionDigits = if (amount >= 1000) 0 else 2
        }.format(amount).replace("NGN", "₦")
    }.getOrDefault("$cur ${"%,.0f".format(amount)}")

    /** Start/end of a named period. */
    fun period(name: String?): Triple<Long, Long, String> {
        val cal = Calendar.getInstance()
        fun startOfDay(c: Calendar) = c.apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        val now = System.currentTimeMillis()
        val p = name?.lowercase()?.trim().orEmpty()
        return when {
            p.contains("last week") -> {
                val s = startOfDay(cal).apply { set(Calendar.DAY_OF_WEEK, firstDayOfWeek); add(Calendar.WEEK_OF_YEAR, -1) }.timeInMillis
                Triple(s, s + 7 * 86_400_000L, "last week")
            }
            p.contains("week") -> Triple(startOfDay(cal).apply { set(Calendar.DAY_OF_WEEK, firstDayOfWeek) }.timeInMillis, now, "this week")
            p.contains("last month") -> {
                val e = startOfDay(cal).apply { set(Calendar.DAY_OF_MONTH, 1) }.timeInMillis
                val s = Calendar.getInstance().apply { timeInMillis = e; add(Calendar.MONTH, -1) }.timeInMillis
                Triple(s, e, "last month")
            }
            p.contains("year") -> Triple(startOfDay(cal).apply { set(Calendar.DAY_OF_YEAR, 1) }.timeInMillis, now, "this year")
            Regex("(\\d+)\\s*day").find(p) != null -> {
                val d = Regex("(\\d+)\\s*day").find(p)!!.groupValues[1].toInt().coerceIn(1, 730)
                Triple(now - d * 86_400_000L, now, "last $d days")
            }
            p.contains("today") -> Triple(startOfDay(cal).timeInMillis, now, "today")
            else -> Triple(startOfDay(cal).apply { set(Calendar.DAY_OF_MONTH, 1) }.timeInMillis, now, "this month")
        }
    }

    fun between(c: Context, from: Long, to: Long) = all(c).filter { it.time in from until to }

    private val dayFmt get() = SimpleDateFormat("EEE d MMM", Locale.getDefault())

    fun line(t: Tx) = "${dayFmt.format(Date(t.time))} · ${if (t.out) "−" else "+"}${money(t.amount, t.currency)} · ${t.merchant.ifBlank { "?" }} · ${t.category}" +
        (t.balance?.let { " · bal ${money(it, t.currency)}" } ?: "")

    fun summary(c: Context, periodName: String?, category: String? = null): String {
        if (all(c).isEmpty()) return "No bank alerts recorded yet. Run scan_bank_alerts (needs SMS access), or wait for bank notifications."
        val (from, to, label) = period(periodName)
        var txs = between(c, from, to)
        if (!category.isNullOrBlank()) txs = txs.filter { it.category.contains(category, true) || it.merchant.contains(category, true) }
        if (txs.isEmpty()) return "No transactions $label${category?.let { " for $it" } ?: ""}."
        val sb = StringBuilder("MONEY — $label${category?.let { " · $it" } ?: ""} (from bank alerts)\n")
        txs.groupBy { it.currency }.forEach { (cur, list) ->
            val out = list.filter { it.out }.sumOf { it.amount }
            val inn = list.filter { !it.out }.sumOf { it.amount }
            sb.append("\n[$cur] Out ${money(out, cur)} · In ${money(inn, cur)} · Net ${if (inn - out >= 0) "+" else "−"}${money(abs(inn - out), cur)} · ${list.size} transactions\n")
            // same length of time before, for comparison
            val prev = between(c, from - (to - from), from).filter { it.currency == cur && it.out }.sumOf { it.amount }
            if (prev > 0) sb.append("Spending vs the period before: ${"%+.0f".format((out - prev) / prev * 100)}% (was ${money(prev, cur)})\n")
            sb.append("By category:\n")
            list.filter { it.out }.groupBy { it.category }.mapValues { (_, v) -> v.sumOf { it.amount } }
                .entries.sortedByDescending { it.value }.forEach { (k, v) -> sb.append("  $k: ${money(v, cur)} (${"%.0f".format(v / out * 100)}%)\n") }
            sb.append("Top payees:\n")
            list.filter { it.out }.groupBy { it.merchant }.mapValues { (_, v) -> v.sumOf { it.amount } to v.size }
                .entries.sortedByDescending { it.value.first }.take(6)
                .forEach { (k, v) -> sb.append("  $k: ${money(v.first, cur)} (${v.second}×)\n") }
            sb.append("Biggest:\n")
            list.filter { it.out }.sortedByDescending { it.amount }.take(4).forEach { sb.append("  ").append(line(it)).append('\n') }
            list.firstOrNull { it.balance != null }?.let { sb.append("Latest balance seen: ${money(it.balance!!, cur)} (${dayFmt.format(Date(it.time))})\n") }
        }
        Budgets.status(c).takeIf { it.isNotBlank() }?.let { sb.append("\n").append(it) }
        return sb.toString().trim()
    }

    fun find(c: Context, query: String?, category: String?, days: Int, out: Boolean?, min: Double?): String {
        val since = System.currentTimeMillis() - days.coerceIn(1, 1000) * 86_400_000L
        val hits = all(c).filter { t ->
            t.time >= since && (out == null || t.out == out) && (min == null || t.amount >= min) &&
                (category.isNullOrBlank() || t.category.contains(category, true)) &&
                (query.isNullOrBlank() || t.merchant.contains(query, true) || t.desc.contains(query, true))
        }
        if (hits.isEmpty()) return "No matching transactions in the last $days days."
        val totals = hits.groupBy { it.currency }.entries.joinToString(" · ") { (cur, l) ->
            "${l.size} totalling out ${money(l.filter { it.out }.sumOf { it.amount }, cur)}, in ${money(l.filter { !it.out }.sumOf { it.amount }, cur)}"
        }
        return "$totals\n" + hits.take(40).joinToString("\n") { line(it) }
    }

    // ---------------------------------------------------------------- subscriptions

    data class Sub(val merchant: String, val amount: Double, val currency: String, val cadence: String, val last: Long, val next: Long, val count: Int)

    fun subscriptions(c: Context): List<Sub> {
        val out = all(c).filter { it.out && it.category !in setOf("Transfers out", "Cash") }
        val subs = mutableListOf<Sub>()
        out.groupBy { it.merchant.lowercase() to it.currency }.forEach { (_, list) ->
            if (list.size < 2) return@forEach
            val sorted = list.sortedBy { it.time }
            val similar = sorted.filter { abs(it.amount - sorted.last().amount) <= sorted.last().amount * 0.12 }
            if (similar.size < 2) return@forEach
            val gaps = similar.zipWithNext { a, b -> (b.time - a.time) / 86_400_000.0 }
            val avg = gaps.average()
            val cadence = when {
                avg in 5.0..9.0 -> "weekly"
                avg in 25.0..35.0 -> "monthly"
                avg in 80.0..100.0 -> "quarterly"
                avg in 350.0..380.0 -> "yearly"
                else -> return@forEach
            }
            if (gaps.any { abs(it - avg) > avg * 0.35 }) return@forEach
            val last = similar.last()
            subs += Sub(last.merchant, last.amount, last.currency, cadence, last.time, last.time + (avg * 86_400_000L).toLong(), similar.size)
        }
        return subs.sortedByDescending { it.amount }
    }

    fun subscriptionsText(c: Context): String {
        val subs = subscriptions(c)
        if (subs.isEmpty()) return "No repeating payments found yet (it needs at least two similar payments to the same place)."
        val stale = System.currentTimeMillis() - 45 * 86_400_000L
        return "REPEATING PAYMENTS (likely subscriptions):\n" + subs.joinToString("\n") { s ->
            "${s.merchant}: ${money(s.amount, s.currency)} ${s.cadence} (${s.count}×, last ${dayFmt.format(Date(s.last))}" +
                (if (s.cadence == "monthly" && s.last < stale) ", may have stopped" else ", next about ${dayFmt.format(Date(s.next))}") + ")"
        } + "\nMonthly total: " + subs.groupBy { it.currency }.entries.joinToString(" · ") { (cur, l) ->
            money(l.sumOf { s -> when (s.cadence) { "weekly" -> s.amount * 4.33; "quarterly" -> s.amount / 3; "yearly" -> s.amount / 12; else -> s.amount } }, cur)
        }
    }
}
