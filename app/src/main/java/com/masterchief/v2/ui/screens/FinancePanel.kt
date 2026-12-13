package com.masterchief.v2.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.masterchief.v2.finance.Budgets
import com.masterchief.v2.finance.Ledger
import com.masterchief.v2.finance.Market
import com.masterchief.v2.finance.MoneyWatch
import com.masterchief.v2.finance.PriceAlerts
import com.masterchief.v2.finance.SolWallet
import com.masterchief.v2.ui.components.HoloButton
import com.masterchief.v2.ui.components.HudPanel
import com.masterchief.v2.ui.components.Readout
import com.masterchief.v2.ui.theme.Spartan
import kotlinx.coroutines.launch

@Composable
fun FinancePanel() {
    val context = LocalContext.current
    val tick = rememberResumeTick()
    val scope = rememberCoroutineScope()
    var change by remember { mutableIntStateOf(0) }
    val accent = Spartan.Ok

    // ---------------- markets state
    val watch = remember(tick, change) { Market.watchlist(context) }
    var quotes by remember { mutableStateOf<Map<String, Market.Quote>>(emptyMap()) }
    var selected by remember { mutableStateOf("solana") }
    var days by remember { mutableIntStateOf(7) }
    var points by remember { mutableStateOf<List<Pair<Long, Double>>>(emptyList()) }
    var marketMsg by remember { mutableStateOf("") }
    var localPrice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(tick, change) {
        quotes = runCatching { Market.quotes(context, watch) }.getOrDefault(emptyMap())
        marketMsg = if (quotes.isEmpty()) "Prices unavailable — check the connection." else ""
    }
    LaunchedEffect(selected, days, tick) {
        points = emptyList()
        points = runCatching { Market.chart(Market.coinById(context, selected), days) }.getOrDefault(emptyList())
        localPrice = quotes[selected]?.let { Market.local(context, it.price) }
    }

    HudPanel(title = "Finance", trailing = "MONEY · MARKETS · WALLET", accent = accent) {
        Text(
            "Your spending from bank alert texts (no bank logins), live crypto prices with alerts and news warnings — Solana first — " +
                "and watch-only wallets. Ask: “how much did I spend on transport this month?”, “show me SOL this week”, " +
                "“alert me if SOL drops below 120”, “should I buy more SOL?”.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )

        // ================================================================ MARKETS
        Spacer(Modifier.height(12.dp))
        Text("MARKETS", style = MaterialTheme.typography.titleSmall, color = accent)
        if (marketMsg.isNotEmpty()) Text(marketMsg, style = MaterialTheme.typography.bodySmall, color = Spartan.Visorgold)
        watch.forEach { coin ->
            val q = quotes[coin.id]
            val up = (q?.ch24h ?: 0.0) >= 0
            Row(
                Modifier.fillMaxWidth().clickable { selected = coin.id }
                    .background(if (selected == coin.id) Spartan.PanelHi else Color.Transparent).padding(vertical = 6.dp, horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(coin.symbol, Modifier.width(64.dp), style = MaterialTheme.typography.titleSmall, color = Spartan.Text)
                Text(q?.let { Market.usd(it.price) } ?: "…", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = Spartan.Text)
                Text(Market.pct(q?.ch24h), style = MaterialTheme.typography.labelMedium, color = if (up) Spartan.Ok else Spartan.Danger)
            }
        }
        // chart of the selected coin
        val coin = Market.coinById(context, selected)
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${coin.symbol} · ${quotes[selected]?.let { Market.usd(it.price) } ?: ""}${localPrice?.let { " ≈ $it" } ?: ""}",
                Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = Spartan.Text
            )
        }
        PriceChart(points, Modifier.fillMaxWidth().height(150.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(1 to "1D", 7 to "7D", 30 to "30D", 365 to "1Y").forEach { (d, label) ->
                HoloButton(label, Modifier.weight(1f), accent = accent, filled = days == d) { days = d }
            }
        }
        if (points.size > 1) {
            val first = points.first().second; val last = points.last().second
            Text(
                "${Market.pct((last - first) / first * 100)} · high ${Market.usd(points.maxOf { it.second })} · low ${Market.usd(points.minOf { it.second })}",
                style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
            )
        }
        Spacer(Modifier.height(6.dp))
        var addCoin by remember { mutableStateOf("") }
        Row(verticalAlignment = Alignment.CenterVertically) {
            HudField(addCoin, { addCoin = it }, "Add a coin, e.g. JUP", Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            HoloButton("Add", accent = accent) {
                val q = addCoin.trim()
                if (q.isNotEmpty()) scope.launch {
                    val c = Market.resolve(context, q)
                    marketMsg = if (c == null) "Couldn't find “$q”." else Market.setWatch(context, c, true)
                    addCoin = ""; change++
                }
            }
            if (selected != "solana") {
                Spacer(Modifier.width(6.dp))
                HoloButton("Remove ${coin.symbol}", accent = Spartan.TextDim) { Market.setWatch(context, coin, false); selected = "solana"; change++ }
            }
        }

        // ================================================================ ALERTS
        Spacer(Modifier.height(12.dp))
        Text("PRICE ALERTS", style = MaterialTheme.typography.titleSmall, color = accent)
        val alerts = remember(tick, change) { PriceAlerts.all(context) }
        if (alerts.isEmpty()) Text("None yet. Checked every 15 minutes; rising and falling alerts have their own sounds.", style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
        alerts.forEach { a ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(PriceAlerts.describe(a), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Spartan.Text)
                HoloButton("✕", accent = Spartan.TextDim) { PriceAlerts.cancel(context, "#${a.id}"); change++ }
            }
        }
        var alertValue by remember { mutableStateOf("") }
        var alertMsg by remember { mutableStateOf("") }
        Spacer(Modifier.height(4.dp))
        HudField(alertValue, { alertValue = it }, "${coin.symbol} price in USD, or % for a move", Modifier.fillMaxWidth(), numeric = true)
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("above" to "Above", "below" to "Below", "move" to "±% 24h").forEach { (kind, label) ->
                HoloButton(label, Modifier.weight(1f), accent = accent) {
                    val v = alertValue.replace(",", "").toDoubleOrNull()
                    if (v != null) scope.launch {
                        alertMsg = PriceAlerts.add(context, coin, kind, v, "24h", repeat = false)
                        alertValue = ""; change++
                    } else alertMsg = "Enter a number first."
                }
            }
        }
        if (alertMsg.isNotEmpty()) Text(alertMsg, style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
        key(change) {
            FinToggle("News early warnings", "Hourly: headlines likely to move your coins (hacks, outages, approvals).", Market.newsAlertsOn(context)) {
                Market.setNewsAlerts(context, it)
            }
        }

        // ================================================================ WALLET
        Spacer(Modifier.height(12.dp))
        Text("SOLANA WALLET — WATCH-ONLY", style = MaterialTheme.typography.titleSmall, color = accent)
        Text(
            "Paste a public address to track balances, token values and activity, with an alert when the balance changes. " +
                "No keys are held here and nothing can be sent. Never type a recovery phrase into any app.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
        val wallets = remember(tick, change) { SolWallet.watched(context) }
        var walletText by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
        LaunchedEffect(wallets) {
            wallets.forEach { w ->
                val v = runCatching {
                    val h = SolWallet.holdings(context, w.address, lookups = 2)
                    "${"%,.4f".format(h.firstOrNull { it.symbol == "SOL" }?.amount ?: 0.0).trimEnd('0').trimEnd('.')} SOL · total ≈ ${Market.usd(h.sumOf { it.usd ?: 0.0 })} · ${h.size - 1} tokens"
                }.getOrElse { "couldn't read right now" }
                walletText = walletText + (w.address to v)
            }
        }
        wallets.forEach { w ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${w.label} · ${SolWallet.short(w.address)}", style = MaterialTheme.typography.labelMedium, color = Spartan.Text)
                    Text(walletText[w.address] ?: "reading…", style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
                }
                HoloButton("✕", accent = Spartan.TextDim) { SolWallet.unwatch(context, w.address); change++ }
            }
        }
        var addr by remember { mutableStateOf("") }
        var walletMsg by remember { mutableStateOf("") }
        HudField(addr, { addr = it.trim() }, "Public Solana address", Modifier.fillMaxWidth())
        Spacer(Modifier.height(4.dp))
        HoloButton("Watch this wallet", Modifier.fillMaxWidth(), accent = accent, enabled = addr.length >= 32) {
            scope.launch {
                walletMsg = if (!SolWallet.valid(addr)) "That isn't a valid Solana address." else SolWallet.watch(context, addr, null).lineSequence().first()
                if (SolWallet.valid(addr)) addr = ""
                change++
            }
        }
        if (walletMsg.isNotEmpty()) Text(walletMsg, style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)

        // ================================================================ SPENDING
        Spacer(Modifier.height(12.dp))
        Text("SPENDING — THIS MONTH", style = MaterialTheme.typography.titleSmall, color = accent)
        val txCount = remember(tick, change) { Ledger.all(context).size }
        val cur = remember(tick, change) { Budgets.mainCurrency(context) }
        val month = remember(tick, change) {
            val (from, to, _) = Ledger.period("this month")
            Ledger.between(context, from, to).filter { it.currency == cur }
        }
        if (txCount == 0) {
            Text(
                "No bank alerts recorded yet. Tap Scan (needs SMS access) — bank alert notifications are also picked up as they arrive.",
                style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
            )
        } else {
            val out = month.filter { it.out }.sumOf { it.amount }
            Readout("Spent", Ledger.money(out, cur), valueColor = Spartan.Text)
            Readout("Received", Ledger.money(month.filter { !it.out }.sumOf { it.amount }, cur), valueColor = Spartan.Ok)
            month.firstOrNull { it.balance != null }?.let { Readout("Last balance seen", Ledger.money(it.balance!!, cur)) }
            Spacer(Modifier.height(6.dp))
            month.filter { it.out }.groupBy { it.category }.mapValues { (_, v) -> v.sumOf { it.amount } }
                .entries.sortedByDescending { it.value }.take(6).forEach { (cat, v) ->
                    val budget = Budgets.all(context)[cat]?.first
                    CategoryBar(cat, Ledger.money(v, cur), if (out > 0) (v / out).toFloat() else 0f,
                        budget?.let { (v / it).toFloat() }, Modifier.fillMaxWidth())
                }
            Budgets.status(context).takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(4.dp)); Text(it, style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
            }
            val subs = remember(tick, change) { Ledger.subscriptions(context) }
            if (subs.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text("Repeating payments: " + subs.take(5).joinToString { "${it.merchant} ${Ledger.money(it.amount, it.currency)}/${it.cadence.removeSuffix("ly")}" },
                    style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
            }
        }
        var moneyMsg by remember { mutableStateOf("") }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            HoloButton("Scan bank alerts", Modifier.weight(1f), accent = accent) {
                moneyMsg = "Scanning…"
                scope.launch { moneyMsg = Ledger.scanSms(context, if (txCount == 0) 120 else null); change++ }
            }
            HoloButton("Money review", Modifier.weight(1f), accent = accent, enabled = txCount > 0) {
                moneyMsg = "Cortana is reviewing your week…"
                scope.launch { moneyMsg = MoneyWatch.weekly(context, deliver = false) }
            }
        }
        if (moneyMsg.isNotEmpty()) Text(moneyMsg, style = MaterialTheme.typography.bodySmall, color = Spartan.Text)
        key(change) {
            FinToggle("Unusual-spend & budget alerts", "When a payment is far above your usual, or a budget hits 80% / 100%.", MoneyWatch.alertsOn(context)) {
                MoneyWatch.setAlertsOn(context, it)
            }
            FinToggle("Sunday money review", "A short read of your week with one or two suggestions, Sunday evening.", MoneyWatch.weeklyOn(context)) {
                MoneyWatch.setWeeklyOn(context, it)
            }
        }
        Text(
            "Set budgets by asking: “budget 60,000 for food this month”. Fix a category: “Bolt is transport”.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )
    }
}

@Composable
private fun key(k: Int, content: @Composable () -> Unit) = androidx.compose.runtime.key(k) { content() }

@Composable
private fun PriceChart(points: List<Pair<Long, Double>>, modifier: Modifier) {
    val up = points.size < 2 || points.last().second >= points.first().second
    val line = if (up) Spartan.Ok else Spartan.Danger
    Canvas(modifier.background(Spartan.Visor)) {
        val gridColor = Spartan.Holo.copy(alpha = 0.12f)
        for (i in 1..3) drawLine(gridColor, Offset(0f, size.height * i / 4), Offset(size.width, size.height * i / 4), 1f)
        if (points.size < 2) return@Canvas
        val min = points.minOf { it.second }; val max = points.maxOf { it.second }
        val span = (max - min).takeIf { it > 0 } ?: 1.0
        val t0 = points.first().first; val t1 = points.last().first
        fun x(t: Long) = (t - t0).toFloat() / (t1 - t0).coerceAtLeast(1) * size.width
        fun y(v: Double) = (size.height * 0.92f - ((v - min) / span).toFloat() * size.height * 0.84f)
        val path = Path()
        points.forEachIndexed { i, (t, v) -> if (i == 0) path.moveTo(x(t), y(v)) else path.lineTo(x(t), y(v)) }
        val fill = Path().apply { addPath(path); lineTo(size.width, size.height); lineTo(0f, size.height); close() }
        drawPath(fill, Brush.verticalGradient(listOf(line.copy(alpha = 0.30f), Color.Transparent)))
        drawPath(path, line.copy(alpha = 0.25f), style = Stroke(width = 8f))
        drawPath(path, line, style = Stroke(width = 2.5f))
        drawCircle(line, 5f, Offset(x(t1), y(points.last().second)))
    }
}

@Composable
private fun CategoryBar(label: String, value: String, share: Float, ofBudget: Float?, modifier: Modifier) {
    Column(modifier.padding(vertical = 3.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Text(label.uppercase(), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = Spartan.TextDim)
            Text(value + (ofBudget?.let { " · ${"%.0f".format(it * 100)}% of budget" } ?: ""), style = MaterialTheme.typography.labelMedium,
                color = if ((ofBudget ?: 0f) > 1f) Spartan.Danger else Spartan.Text)
        }
        Box(Modifier.fillMaxWidth().height(5.dp).background(Spartan.Panel)) {
            Box(Modifier.fillMaxWidth(share.coerceIn(0.02f, 1f)).fillMaxHeight()
                .background(if ((ofBudget ?: 0f) > 1f) Spartan.Danger else Spartan.Ok.copy(alpha = 0.8f)))
        }
    }
}

@Composable
private fun HudField(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier, numeric: Boolean = false) {
    Box(modifier.background(Spartan.Panel).padding(horizontal = 10.dp, vertical = 9.dp)) {
        BasicTextField(
            value = value, onValueChange = onChange, singleLine = true,
            textStyle = MaterialTheme.typography.labelMedium.copy(color = Spartan.Text),
            cursorBrush = SolidColor(Spartan.Ok),
            keyboardOptions = if (numeric) KeyboardOptions(keyboardType = KeyboardType.Decimal) else KeyboardOptions.Default,
            modifier = Modifier.fillMaxWidth(),
            decorationBox = { inner ->
                if (value.isEmpty()) Text(hint, style = MaterialTheme.typography.labelMedium, color = Spartan.TextDim)
                inner()
            }
        )
    }
}

@Composable
private fun FinToggle(title: String, sub: String, value: Boolean, onChange: (Boolean) -> Unit) {
    var v by remember(value) { mutableStateOf(value) }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title.uppercase(), style = MaterialTheme.typography.titleSmall, color = Spartan.Text)
            Text(sub, style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
        }
        Switch(
            checked = v, onCheckedChange = { v = it; onChange(it) },
            colors = SwitchDefaults.colors(checkedThumbColor = Spartan.Ok, checkedTrackColor = Spartan.Ok.copy(alpha = 0.35f))
        )
    }
}
