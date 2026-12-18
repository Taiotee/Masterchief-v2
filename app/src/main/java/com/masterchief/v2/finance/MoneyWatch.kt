package com.masterchief.v2.finance

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.masterchief.v2.MainActivity
import com.masterchief.v2.R
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.ai.ChatMessage
import com.masterchief.v2.ai.Role
import com.masterchief.v2.conversation.Persona
import com.masterchief.v2.sound.Sfx
import com.masterchief.v2.sound.Tones
import org.json.JSONObject
import java.util.Calendar

/** Monthly budgets per category. */
object Budgets {
    private const val PREFS = "finance"

    fun all(c: Context): Map<String, Pair<Double, String>> = runCatching {
        val o = JSONObject(c.getSharedPreferences(PREFS, 0).getString("budgets", "{}") ?: "{}")
        o.keys().asSequence().associateWith { k -> o.getJSONObject(k).let { it.getDouble("a") to it.getString("c") } }
    }.getOrDefault(emptyMap())

    fun set(c: Context, category: String, amount: Double, currency: String?): String {
        val cat = if (category.equals("total", true) || category.equals("overall", true)) "Total"
        else Ledger.categories.firstOrNull { it.equals(category, true) } ?: Ledger.categories.firstOrNull { it.contains(category, true) }
        ?: return "Unknown category “$category”. Use Total or one of: ${Ledger.categories.take(16).joinToString()}"
        val prefs = c.getSharedPreferences(PREFS, 0)
        val o = JSONObject(prefs.getString("budgets", "{}") ?: "{}")
        if (amount <= 0) o.remove(cat) else o.put(cat, JSONObject().put("a", amount).put("c", currency ?: mainCurrency(c)))
        prefs.edit().putString("budgets", o.toString()).apply()
        if (amount > 0) runCatching { com.masterchief.v2.extras.Medals.award(c, "budget_hawk") }
        return if (amount <= 0) "Removed the $cat budget." else "Budget set: $cat ${Ledger.money(amount, currency ?: mainCurrency(c))} a month.\n" + status(c)
    }

    fun mainCurrency(c: Context): String =
        Ledger.all(c).take(200).groupingBy { it.currency }.eachCount().maxByOrNull { it.value }?.key ?: Ledger.defaultCurrency()

    data class State(val category: String, val limit: Double, val currency: String, val spent: Double) {
        val pct get() = if (limit > 0) spent / limit * 100 else 0.0
    }

    fun states(c: Context): List<State> {
        val (from, to, _) = Ledger.period("this month")
        val month = Ledger.between(c, from, to).filter { it.out }
        return all(c).map { (cat, v) ->
            val (limit, cur) = v
            val spent = month.filter { it.currency == cur && (cat == "Total" || it.category == cat) }.sumOf { it.amount }
            State(cat, limit, cur, spent)
        }
    }

    fun status(c: Context): String {
        val s = states(c)
        if (s.isEmpty()) return ""
        val cal = Calendar.getInstance()
        val day = cal.get(Calendar.DAY_OF_MONTH)
        val days = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
        return "BUDGETS this month (day $day of $days):\n" + s.joinToString("\n") { b ->
            val projected = b.spent / day * days
            "  ${b.category}: ${Ledger.money(b.spent, b.currency)} of ${Ledger.money(b.limit, b.currency)} (${"%.0f".format(b.pct)}%)" +
                when {
                    b.spent > b.limit -> " — OVER by ${Ledger.money(b.spent - b.limit, b.currency)}"
                    projected > b.limit * 1.05 -> " — on pace for ${Ledger.money(projected, b.currency)}"
                    else -> " — on track, ${Ledger.money(b.limit - b.spent, b.currency)} left"
                }
        }
    }
}

/** Watches money as it moves: unusual spends, budgets crossing 80% / 100%, and the weekly money review. */
object MoneyWatch {
    private const val PREFS = "finance"
    const val CHANNEL = "money"

    fun alertsOn(c: Context) = c.getSharedPreferences(PREFS, 0).getBoolean("money_alerts", true)
    fun setAlertsOn(c: Context, on: Boolean) = c.getSharedPreferences(PREFS, 0).edit().putBoolean("money_alerts", on).apply()
    fun weeklyOn(c: Context) = c.getSharedPreferences(PREFS, 0).getBoolean("weekly_review", true)
    fun setWeeklyOn(c: Context, on: Boolean) = c.getSharedPreferences(PREFS, 0).edit().putBoolean("weekly_review", on).apply()

    /** A new transaction just arrived. */
    fun onNew(c: Context, t: Ledger.Tx) {
        if (!t.out || !alertsOn(c)) return
        unusual(c, t)?.let { notify(c, "Unusual spend", it, 46001 + (t.id.hashCode() and 0xFF)) }
        budgetCheck(c)
    }

    /** Is this payment far bigger than usual for its category or overall? */
    fun unusual(c: Context, t: Ledger.Tx): String? {
        val since = t.time - 90 * 86_400_000L
        val past = Ledger.all(c).filter { it.out && it.currency == t.currency && it.id != t.id && it.time in since until t.time }
        if (past.size < 8) return null
        fun median(v: List<Double>) = v.sorted().let { if (it.isEmpty()) 0.0 else it[it.size / 2] }
        val sameCat = past.filter { it.category == t.category }.map { it.amount }
        val p95 = past.map { it.amount }.sorted().let { it[(it.size * 0.95).toInt().coerceAtMost(it.size - 1)] }
        val catMedian = median(sameCat)
        val big = when {
            sameCat.size >= 4 && t.amount > catMedian * 4 && t.amount > p95 -> "${"%.0f".format(t.amount / catMedian)}× your usual ${t.category.lowercase()} payment"
            t.amount > p95 * 2 -> "one of your biggest payments in 3 months"
            else -> null
        } ?: return null
        val newPlace = past.none { it.merchant.equals(t.merchant, true) }
        return "${Ledger.money(t.amount, t.currency)} to ${t.merchant} — $big${if (newPlace) ", and somewhere you haven't paid before" else ""}. " +
            "If this wasn't you, contact your bank now."
    }

    private fun budgetCheck(c: Context) {
        val prefs = c.getSharedPreferences(PREFS, 0)
        val month = Calendar.getInstance().let { "${it.get(Calendar.YEAR)}-${it.get(Calendar.MONTH)}" }
        Budgets.states(c).forEach { b ->
            val level = when { b.pct >= 100 -> 100; b.pct >= 80 -> 80; else -> return@forEach }
            val key = "budget_${b.category}_${month}_$level"
            if (prefs.getBoolean(key, false)) return@forEach
            prefs.edit().putBoolean(key, true).apply()
            val text = if (level == 100) "You've gone past your ${b.category} budget: ${Ledger.money(b.spent, b.currency)} of ${Ledger.money(b.limit, b.currency)}."
            else "You've used ${"%.0f".format(b.pct)}% of your ${b.category} budget (${Ledger.money(b.spent, b.currency)} of ${Ledger.money(b.limit, b.currency)})."
            notify(c, "Budget: ${b.category}", text, 46300 + (b.category.hashCode() and 0xFF))
        }
    }

    /** The weekly money review: a short, honest read of the week with one or two pieces of advice. */
    suspend fun weekly(c: Context, deliver: Boolean): String {
        val facts = buildString {
            append(Ledger.summary(c, "last 7 days")).append("\n\n")
            append("THE WEEK BEFORE:\n").append(
                Ledger.between(c, System.currentTimeMillis() - 14 * 86_400_000L, System.currentTimeMillis() - 7 * 86_400_000L)
                    .filter { it.out }.groupBy { it.currency }.entries.joinToString("\n") { (cur, l) -> "Out ${Ledger.money(l.sumOf { it.amount }, cur)}" }
            ).append("\n\n")
            append(Ledger.subscriptionsText(c)).append("\n\n")
            append(Budgets.status(c))
        }
        if (Ledger.all(c).isEmpty()) return "No bank alerts recorded yet, so there's nothing to review."
        val text = runCatching {
            SpartanApp.instance.router.chat(
                Role.CORTANA,
                "You are Cortana giving the user their weekly money review on their phone. From ONLY these facts (taken from their bank " +
                    "alerts), write at most 120 words: what went out and in, what changed vs the week before, the biggest drains, anything " +
                    "odd, subscriptions worth checking, budget status, then 1–2 specific, practical suggestions. Warm, direct, no lecturing, " +
                    "plain text, no markdown symbols.",
                listOf(ChatMessage(true, facts)),
            ).text.trim()
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: facts.take(1200)
        if (deliver) {
            notify(c, "💰 Weekly money review", text, 46500)
            runCatching { SpartanApp.instance.conversation.note(Persona.CORTANA, "💰 WEEKLY MONEY REVIEW\n$text") }
            c.getSharedPreferences(PREFS, 0).edit().putLong("weekly_last", System.currentTimeMillis()).apply()
        }
        return text
    }

    /** Sunday evening, once a week. */
    fun weeklyDue(c: Context): Boolean {
        if (!weeklyOn(c)) return false
        val cal = Calendar.getInstance()
        val last = c.getSharedPreferences(PREFS, 0).getLong("weekly_last", 0)
        return cal.get(Calendar.DAY_OF_WEEK) == Calendar.SUNDAY && cal.get(Calendar.HOUR_OF_DAY) >= 18 &&
            System.currentTimeMillis() - last > 5 * 86_400_000L && Ledger.all(c).isNotEmpty()
    }

    fun notify(
        c: Context, title: String, text: String, id: Int, sfx: Sfx = Sfx.NUDGE, ask: String? = null,
        channel: String = CHANNEL, channelName: String = "Money alerts",
    ) {
        if (ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = c.getSystemService(NotificationManager::class.java)
        val ch = Tones.channel(c, channel, channelName, NotificationManager.IMPORTANCE_HIGH, sfx)
        val intent = Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(MainActivity.EXTRA_OPEN, MainActivity.OPEN_CORTANA)
            .putExtra(MainActivity.EXTRA_ASK, ask ?: "Tell me more about this: $title — $text")
        val open = PendingIntent.getActivity(c, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val (level, persona) = when {
            channel == "wallet" || channel == "scam" -> com.masterchief.v2.auto.Discretion.Level.URGENT to com.masterchief.v2.conversation.Persona.CHIEF
            channel.startsWith("market_up") || channel.startsWith("market_down") -> com.masterchief.v2.auto.Discretion.Level.IMPORTANT to com.masterchief.v2.conversation.Persona.CORTANA
            channel == "market_news" -> com.masterchief.v2.auto.Discretion.Level.NORMAL to com.masterchief.v2.conversation.Persona.CORTANA
            channel == "debrief" || title.contains("weekly", ignoreCase = true) -> com.masterchief.v2.auto.Discretion.Level.LOW to com.masterchief.v2.conversation.Persona.CORTANA
            title.startsWith("Budget") -> com.masterchief.v2.auto.Discretion.Level.NORMAL to com.masterchief.v2.conversation.Persona.CORTANA
            else -> com.masterchief.v2.auto.Discretion.Level.IMPORTANT to com.masterchief.v2.conversation.Persona.CORTANA
        }
        val handled = com.masterchief.v2.auto.Discretion.alert(c, "money:$channel", level, title, text, persona, sfx)
        nm.notify(
            id,
            NotificationCompat.Builder(c, ch)
                .setSilent(handled)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(open).setAutoCancel(true).build()
        )
    }
}

/** Money facts for Cortana's proactive check: bills coming up, budgets running hot, odd payments. */
object MoneySignals {
    fun text(c: Context): String {
        if (Ledger.all(c).isEmpty()) return ""
        val now = System.currentTimeMillis()
        val sb = StringBuilder()
        Ledger.subscriptions(c).filter { it.next in now..(now + 3 * 86_400_000L) }.takeIf { it.isNotEmpty() }?.let { due ->
            sb.append("MONEY — repeating payments due in the next 3 days: ")
                .append(due.joinToString { "${it.merchant} ${Ledger.money(it.amount, it.currency)}" }).append('\n')
        }
        val cal = Calendar.getInstance()
        val day = cal.get(Calendar.DAY_OF_MONTH); val days = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
        Budgets.states(c).filter { it.spent / day * days > it.limit * 1.1 }.takeIf { it.isNotEmpty() }?.let { hot ->
            sb.append("MONEY — budgets on pace to overspend: ").append(hot.joinToString { "${it.category} ${"%.0f".format(it.pct)}% used on day $day" }).append('\n')
        }
        Ledger.all(c).filter { it.out && it.time > now - 86_400_000L }.mapNotNull { MoneyWatch.unusual(c, it) }.take(2).forEach {
            sb.append("MONEY — unusual payment today: ").append(it).append('\n')
        }
        return sb.toString().trim()
    }
}
