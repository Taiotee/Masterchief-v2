package com.masterchief.v2.docs

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.max
import kotlin.math.min

/**
 * The sums in a document, worked out on the phone: an AI is poor at adding up long lists, so it only explains these.
 * Bank and card statements are checked against the bank's own balances. No Android code: FiguresTest checks it on every build.
 */
object Figures {
    /** One payment. [out] is null when the document doesn't tell the direction. */
    class Pay(val date: LocalDate, val what: String, val amount: BigDecimal, var out: Boolean?, val balance: BigDecimal?)
    class Statement(val pays: List<Pay>, val opening: BigDecimal?, val closing: BigDecimal?, val checked: Int, val wrong: List<String>, val unread: List<String>, val sign: String, val guessed: Boolean)

    // ---------------------------------------------------------------- numbers and dates

    private val SUM = Regex("^\\(?\\s*([-+−–])?\\s*(?:GBP|USD|EUR|NGN|[£$€₦])?\\s*([-+−–])?\\s*(\\d{1,3}(?:,\\d{3})+(?:\\.\\d+)?|\\d+(?:\\.\\d+)?)\\s*(?:GBP|USD|EUR|NGN|[£$€₦])?\\s*([-+−–])?\\s*(CR|DR|OD|D|C)?\\s*\\)?$", RegexOption.IGNORE_CASE)
    private class Num(val v: BigDecimal, val minus: Boolean, val plus: Boolean)

    private fun money(cell: String, cents: Boolean): Num? {
        val t = cell.trim(); if (t.isEmpty()) return null
        val m = SUM.find(t) ?: Regex("^(\\d{1,3}(?:\\.\\d{3})*,\\d{2})(\\s*[-+])?$").find(t)?.let { return Num(BigDecimal(it.groupValues[1].replace(".", "").replace(',', '.')), '-' in it.groupValues[2], '+' in it.groupValues[2]) } ?: return null
        val n = m.groupValues[3]
        if (cents && !Regex("\\.\\d{2}$").containsMatchIn(n)) return null
        val signs = m.groupValues[1] + m.groupValues[2] + m.groupValues[4]; val word = m.groupValues[5].uppercase()
        val minus = signs.any { it in "-−–" } || (t.startsWith("(") && t.endsWith(")")) || word in setOf("DR", "OD", "D")
        return Num(BigDecimal(n.replace(",", "")), minus, '+' in signs || word in setOf("CR", "C"))
    }

    /** The number in a cell of any table, or null. */
    fun value(cell: String): BigDecimal? {
        val t = cell.trim().removeSuffix("%").trim()
        return money(t, false)?.let { if (it.minus) it.v.negate() else it.v }
    }

    private const val MON = "(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\\.?"
    private val WORDY = Regex("^(?:(?:mon|tue|wed|thu|fri|sat|sun)[a-z]*,?\\s+)?(\\d{1,2})(?:st|nd|rd|th)?[\\s\\-/.]*$MON(?:[\\s\\-/,.]*(\\d{4}|\\d{2})(?![\\d.,:]))?(?=$|[^a-z0-9])", RegexOption.IGNORE_CASE)
    private val WORDY_US = Regex("^$MON\\s+(\\d{1,2})(?:st|nd|rd|th)?(?:,?\\s+(\\d{4}))?(?=$|[^a-z0-9.])", RegexOption.IGNORE_CASE)
    private val ISO = Regex("^(\\d{4})[-/.](\\d{1,2})[-/.](\\d{1,2})(?=$|\\D)")
    private val SLASH = Regex("^(\\d{1,2})[-/.](\\d{1,2})[-/.](\\d{4}|\\d{2})(?=$|\\D)")
    private val SHORT = Regex("^(\\d{1,2})/(\\d{1,2})(?=$|\\s)")
    private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

    private class Day(val y: Int?, val m: Int, val d: Int, val length: Int) {
        fun on(year: Int): LocalDate? = runCatching { LocalDate.of(y ?: year, m, d) }.getOrNull()
    }

    private fun day(cell: String, american: Boolean): Day? {
        val t = cell.trimStart(); val skip = cell.length - t.length
        fun year(s: String) = s.toIntOrNull()?.let { if (it < 100) 2000 + it else it }
        fun month(s: String) = MONTHS.indexOf(s.lowercase().take(3)) + 1
        ISO.find(t)?.let { return Day(it.groupValues[1].toInt(), it.groupValues[2].toInt(), it.groupValues[3].toInt(), skip + it.value.length) }
        WORDY.find(t)?.let { return Day(year(it.groupValues[3]), month(it.groupValues[2]), it.groupValues[1].toInt(), skip + it.value.length) }
        WORDY_US.find(t)?.let { return Day(year(it.groupValues[3]), month(it.groupValues[1]), it.groupValues[2].toInt(), skip + it.value.length) }
        val s = SLASH.find(t) ?: SHORT.find(t) ?: return null
        val a = s.groupValues[1].toInt(); val b = s.groupValues[2].toInt()
        val (d, m) = if (american) b to a else a to b
        return if (m in 1..12 && d in 1..31) Day(s.groupValues.getOrNull(3)?.let { year(it) }, m, d, skip + s.value.length) else null
    }

    fun date(cell: String): LocalDate? = day(cell, false)?.takeIf { it.y != null }?.on(0)

    // ---------------------------------------------------------------- statements

    private enum class Col { DATE, WHAT, OUT, IN, AMOUNT, BALANCE, OTHER }

    private fun heading(t: String): Col? {
        val s = t.lowercase().replace(Regex("[^a-z/& ]"), " ").replace(Regex("\\b(gbp|usd|eur|ngn)\\b"), " ").replace(Regex("\\s+"), " ").trim()
        if (s.isEmpty() || s.length > 45) return null
        fun has(r: String) = Regex(r).containsMatchIn(s)
        return when {
            has("\\bbalance\\b") -> Col.BALANCE
            has("^(transaction |trans |posting |posted |value |booking |completed |started |entry )?date\\b|^date( |$)|^(posted|day)$") -> Col.DATE
            has("debit.*credit|credit.*debit|in ?/ ?out") -> Col.AMOUNT
            has("description|details|narrative|payee|merchant|particulars|memo|counter ?party|^name$|^transactions?$") -> Col.WHAT
            has("paid out|money out|payments? out|withdraw|\\bdebits?\\b|\\bspent\\b|\\bout\\b") -> Col.OUT
            has("paid in|money in|payments? in|deposit|\\bcredits?\\b|^receipts$|\\breceived\\b|\\bin\\b") -> Col.IN
            has("^(transaction |local |billing )?(amount|value|sum)\\b") -> Col.AMOUNT
            has("^reference$") -> Col.WHAT
            has("type|code|category|currency|status|card|number|reference|account|fee|notes|address|city|state|location|product|sort|country|time|id") -> Col.OTHER
            else -> null
        }
    }

    private val START = Regex("(balance )?brought forward|opening balance|start(ing)? balance|previous (statement )?balance|balance (at|from) (start|last statement|previous)|^b/?fwd|balance b/?f", RegexOption.IGNORE_CASE)
    private val END = Regex("(balance )?carried forward|closing balance|end(ing)? balance|new balance|balance c/?f", RegexOption.IGNORE_CASE)
    private val NOT_ONE = Regex("^(sub ?)?totals?\\b|^total (paid|money|payments|in|out|debits?|credits?)", RegexOption.IGNORE_CASE)
    private val CARD = Regex("credit card|minimum payment|credit limit|card ?member|payment due", RegexOption.IGNORE_CASE)

    private class Raw(val day: Day?, val what: String, val out: Num?, val inn: Num?, val amt: Num?, val bal: Num?, val part: Int, val out0: Boolean? = null)

    /** The payments in a bank or card statement (or a bank's CSV), or null if this isn't one. */
    fun statement(r: Reading): Statement? {
        val slashes = r.tables.flatMap { t -> t.rows.mapNotNull { row -> row.firstNotNullOfOrNull { c -> SLASH.find(c.trim()) } } }
        val american = slashes.any { it.groupValues[2].toInt() > 12 } && slashes.none { it.groupValues[1].toInt() > 12 }
        // some banks print a payment over two or three lines with the sum on the last one, others on the first
        val sumLast = r.tables.filter { it.cols.isNotEmpty() }.flatMap { it.rows }.filter { day(it.firstOrNull { c -> c.isNotBlank() }.orEmpty(), american) != null }
            .let { l -> l.size >= 5 && l.count { row -> row.none { c -> money(c, true) != null } } * 20 > l.size }
        val raws = ArrayList<Raw>(); val unread = ArrayList<String>()
        var map: Map<Int, Col>? = null; var where: List<Pair<Float, Float>> = emptyList(); var width = 0; var part = 0
        for (t in r.tables) {
            var pending: Raw? = null; var from = 0; var mine: Map<Int, Col>? = null
            if (map != null) {   // a page without headings: the same columns as on the page before
                val m = map!!
                mine = if (t.cols.isNotEmpty() && where.isNotEmpty()) {
                    val now = HashMap<Int, Col>()
                    m.forEach { (i, c) ->
                        val (a, b) = where[i]
                        t.cols.indices.maxByOrNull { min(b, t.cols[it].second) - max(a, t.cols[it].first) }?.takeIf { min(b, t.cols[it].second) > max(a, t.cols[it].first) }?.let { now.putIfAbsent(it, c) }
                    }
                    now.takeIf { it.containsValue(Col.DATE) }
                } else m.takeIf { t.rows.maxOf { it.size } == width }
            }
            while (from < t.rows.size) {
                val (h, used) = headings(t.rows, from) ?: (null to 1)
                if (h != null) {
                    // headings may stand beside their column in a table of its own; the ones above money count most
                    if (h.values.count { it == Col.DATE } > 1) { val first = h.filterValues { it == Col.DATE }.keys.min(); mine = h.mapValues { (i, c) -> if (c == Col.DATE && i != first) Col.OTHER else c } } else mine = h
                    map = mine; where = t.cols; width = t.rows.maxOf { it.size }
                    pending = null; from += used; continue
                }
                val m = mine
                if (m != null) {
                    val row = t.rows[from]
                    fun cell(c: Col) = m.filterValues { it == c }.keys.sorted().joinToString(" ") { row.getOrElse(it) { "" } }.trim()
                    val cents = t.cols.isNotEmpty()
                    var dateCell = cell(Col.DATE); var what = cell(Col.WHAT)
                    val d = day(dateCell, american)
                    if (d != null) what = (dateCell.drop(d.length).trim().takeIf { x -> x.any { it.isLetter() } && !Regex("^\\d{1,2}:").containsMatchIn(x) }.orEmpty() + " " + what).trim()
                    else what = "$dateCell $what".trim()
                    if (what.isBlank() || cents) row.indices.filter { m[it] == null || (m[it] == Col.OTHER && what.isBlank()) }.map { row[it].trim() }.filter { x -> x.any { it.isLetter() } }.forEach { what = "$it $what".trim() }
                    val now = Raw(d, what, money(cell(Col.OUT), cents), money(cell(Col.IN), cents), money(cell(Col.AMOUNT), cents), money(cell(Col.BALANCE), cents), part,
                        if (cell(Col.OUT).isNotEmpty() || cell(Col.IN).isNotEmpty()) null else row.firstNotNullOfOrNull { c -> when (c.trim().lowercase()) { "debit", "dr", "d", "out" -> true; "credit", "cr", "c", "in" -> false; else -> null } })
                    val sums = now.out != null || now.inn != null || now.amt != null
                    when {
                        NOT_ONE.containsMatchIn(what) -> pending = null
                        sums || now.bal != null -> {
                            val p = pending; pending = null
                            raws += if (p == null) now else Raw(now.day ?: p.day, (p.what + " " + now.what).trim(), now.out, now.inn, now.amt, now.bal, part, now.out0)
                        }
                        // lines without a sum: the start of the next payment, or more about the last one
                        what.isBlank() && d == null -> {}
                        d != null || pending != null || (sumLast && cents) -> pending = Raw(d ?: pending?.day, ((pending?.what ?: "") + " " + what).trim(), null, null, null, null, part)
                        cents && raws.isNotEmpty() && what.length < 60 -> raws[raws.lastIndex].let { l -> raws[raws.lastIndex] = Raw(l.day, "${l.what} $what".take(160), l.out, l.inn, l.amt, l.bal, l.part, l.out0) }
                    }
                    if (!sums && now.bal == null && d != null && row.any { value(it) != null && it.contains('.') }) unread += Layout.line(row)
                }
                from++
            }
            part++
        }
        if (raws.count { it.day != null } < 2) return null

        // years that aren't written beside the day
        val years = Regex("\\b(20[0-4]\\d)\\b").findAll(r.text.take(6000)).map { it.value.toInt() }.toList()
        val written = raws.mapNotNull { it.day?.y }
        var year = written.firstOrNull() ?: years.groupingBy { it }.eachCount().maxByOrNull { it.value * 100 + 1 }?.key ?: LocalDate.now().year
        if (written.isEmpty() && years.isNotEmpty()) {
            // "12 Dec 2025 to 11 Jan 2026": the first payments belong to the year that starts the period
            val ms = raws.mapNotNull { it.day?.m }; if (12 in ms && 1 in ms) { val hi = years.max(); year = if (ms.first() == 12) (if (hi - 1 in years) hi - 1 else hi) else hi }
        }
        val card = raws.none { it.out != null || it.inn != null } && (CARD.containsMatchIn(r.text.take(8000)) ||
            raws.none { it.bal != null } && raws.any { it.amt?.minus == true && Regex("payment.{0,20}(received|thank)|thank you", RegexOption.IGNORE_CASE).containsMatchIn(it.what) })
        val minus = raws.count { it.amt?.minus == true }; val plus = raws.count { it.amt?.plus == true }
        var last: Day? = null; var y = year; var opening: BigDecimal? = null; var closing: BigDecimal? = null
        class Step(val pay: Pay?, val bal: BigDecimal?, val fresh: Boolean)
        val steps = ArrayList<Step>()
        for (q in raws) {
            val bal = q.bal?.let { if (it.minus) it.v.negate() else it.v }
            if (START.containsMatchIn(q.what) && (bal ?: q.amt?.v) != null) { val b = bal ?: q.amt!!.v; if (opening == null) opening = b; steps += Step(null, b, true); q.day?.let { last = it }; continue }
            if (END.containsMatchIn(q.what) && (bal ?: q.amt?.v) != null) { closing = bal ?: q.amt!!.v; steps += Step(null, closing, false); continue }
            val d = q.day ?: last ?: continue
            last?.let { l -> if (d.y == null && l.y == null) { if (l.m == 12 && d.m == 1) y++ else if (l.m == 1 && d.m == 12) y-- } }
            last = d; d.y?.let { y = it }
            val date = d.on(y)
            fun add(n: Num, out: Boolean?) { if (n.v.signum() != 0 && date != null) steps += Step(Pay(date, q.what, n.v, out, null), null, false) }
            var any = false
            q.out?.let { any = true; add(it, !(it.minus && it.plus) && !(q.out.plus)) }
            q.inn?.let { any = true; add(it, false) }
            q.amt?.let {
                any = true
                add(it, when {
                    q.out0 != null -> q.out0
                    it.plus -> false
                    it.minus -> !card || plus > 0
                    card -> true
                    minus > 0 -> false
                    plus > 0 -> true
                    else -> null
                })
            }
            if (bal != null) {
                if (any && steps.lastOrNull()?.pay != null) steps[steps.lastIndex] = steps.last().let { s -> Step(Pay(s.pay!!.date, s.pay.what, s.pay.amount, s.pay.out, bal), bal, false) }
                else if (!any) steps += Step(null, bal, false)
            }
        }
        val dated = steps.mapNotNull { it.pay }
        if (dated.size < 2) return null
        if (dated.first().date > dated.last().date) steps.reverse()   // newest first, as banks export it

        // follow the bank's own balance: it settles the direction where that isn't written, and proves the sums
        var known: BigDecimal? = null; var since = BigDecimal.ZERO; var checked = 0; val wrong = ArrayList<String>(); var sure = true; val open = ArrayList<Pay>()
        for (s in steps) {
            if (s.fresh) { known = s.bal; since = BigDecimal.ZERO; sure = true; open.clear(); continue }
            s.pay?.let { p -> if (p.out == null) open += p else since += if (p.out == true) p.amount.negate() else p.amount }
            val b = s.bal ?: continue
            val k = known
            if (k != null) {
                val need = b - k - since
                if (open.isNotEmpty() && open.size <= 12) {
                    // which of them went out so that the balance comes right?
                    val fits = (0 until (1 shl open.size)).filter { mask -> open.indices.sumOf { i -> if (mask shr i and 1 == 1) open[i].amount.negate() else open[i].amount }.compareTo(need) == 0 }
                    if (fits.size == 1) { open.forEachIndexed { i, p -> p.out = fits[0] shr i and 1 == 1 }; checked++ } else if (fits.isEmpty()) sure = false
                } else if (open.isNotEmpty()) sure = false
                else if (need.signum() == 0) checked++
                else if (sure) wrong += "${s.pay?.date ?: "closing balance"}: the bank says ${b.toPlainString()}, the payments make ${(k + since).toPlainString()}"
            }
            known = b; since = BigDecimal.ZERO; open.clear(); sure = true
        }
        val pays = steps.mapNotNull { it.pay }
        // an ordinary list with dates and prices isn't a statement
        if (pays.count { it.out != null } * 10 < pays.size * 6) return null
        if (pays.none { it.out == false } && pays.none { it.balance != null } && !card && raws.none { it.out != null || it.out0 != null }) return null
        val sign = listOf("£", "€", "₦", "$").map { s -> s to r.text.count { it == s[0] } }.filter { it.second > 0 }.maxByOrNull { it.second }?.first
            ?: listOf("GBP" to "£", "EUR" to "€", "NGN" to "₦", "USD" to "$").firstOrNull { it.first in r.text }?.second ?: ""
        val first = pays.firstOrNull { it.balance != null }
        val before = opening ?: first?.takeIf { it === pays.first() && it.out != null }?.let { if (it.out == true) it.balance!! + it.amount else it.balance!! - it.amount }
        return Statement(pays, before, closing ?: pays.lastOrNull { it.balance != null }?.balance, checked, wrong, unread, sign, raws.none { it.bal != null || it.out != null || it.inn != null })
    }

    /** The columns named in row [at] (or in it and the next line together), and how many rows that took. */
    private fun headings(rows: List<List<String>>, at: Int): Pair<Map<Int, Col>, Int>? {
        fun look(row: List<String>): Map<Int, Col>? {
            if (row.any { value(it) != null } || row.count { it.isNotBlank() } < 3) return null
            val m = HashMap<Int, Col>(); row.forEachIndexed { i, t -> heading(t)?.let { m[i] = it } }
            // exports often name a sum twice (amount, local amount, money out): the plainest one counts
            for (c in listOf(Col.OUT, Col.IN, Col.AMOUNT, Col.BALANCE)) m.filterValues { it == c }.keys.sorted().drop(1).forEach { m[it] = Col.OTHER }
            if (m.containsValue(Col.OUT) && m.containsValue(Col.IN)) m.filterValues { it == Col.AMOUNT }.keys.toList().forEach { m[it] = Col.OTHER }
            val k = m.values.toSet()
            return m.takeIf { Col.DATE in k && (Col.OUT in k || Col.IN in k || Col.AMOUNT in k) && (Col.WHAT in k || Col.BALANCE in k || k.size >= 3) }
        }
        val a = rows[at]
        rows.getOrNull(at + 1)?.let { b ->
            if (b.none { c -> c.any { it.isDigit() } } && a.count { it.isNotBlank() } >= 2) {
                val both = look((0 until max(a.size, b.size)).map { (a.getOrElse(it) { "" } + " " + b.getOrElse(it) { "" }).trim() })
                if (both != null && both.size > (look(a)?.size ?: 0)) return both to 2
            }
        }
        return look(a)?.let { it to 1 }
    }

    // ---------------------------------------------------------------- telling about a statement

    private fun f(v: BigDecimal, s: String = ""): String {
        val a = v.abs().setScale(2, RoundingMode.HALF_UP).toPlainString(); val dot = a.indexOf('.')
        return (if (v.signum() < 0) "-" else "") + s + a.substring(0, dot).reversed().chunked(3).joinToString(",").reversed() + a.substring(dot)
    }
    private fun List<Pay>.sum() = fold(BigDecimal.ZERO) { a, p -> a + p.amount }

    private val NOISE = Regex(
        "\\b(card (payment|purchase|transaction)( to)?|contactless( payment)?|direct debit( to)?|standing order( to)?|faster payments?( received)?( from)?|bill payment( to)?|" +
            "online (payment|transfer)( to)?|mobile (payment|transfer)( to)?|visa|vis|ddr?|bacs|chaps|fpo|fpi|fps|bgc|tfr|obp|ref(erence)?|mandate( no)?|payment to|payment from|transfer (to|from)|pos|apple pay|google pay|on)\\b|" +
            "\\b\\d{1,2} ?(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*( ?\\d{2,4})?\\b|\\b[a-z]*\\d[a-z0-9]*\\b|[^\\p{L}&'. ]", RegexOption.IGNORE_CASE)

    /** A payee's name without references and dates: "CARD PAYMENT TO TESCO STORES 3021 ON 04 JAN" → "Tesco Stores". */
    fun payee(what: String): String {
        val w = what.replace(Regex("^\\W*(cr|dr|vis|bp|so|dd|atm|obp|chq|fpi|fpo|tfr|ib|cc)\\b", RegexOption.IGNORE_CASE), " ").replace(NOISE, " ").split(' ').map { it.trim('.', '\'') }.filter { it.isNotEmpty() }.take(3)
        return w.joinToString(" ") { it.lowercase().replaceFirstChar { c -> c.uppercase() } }.ifBlank { what.trim().take(30).ifBlank { "(no name)" } }
    }
    private fun key(what: String) = payee(what).split(' ').take(2).joinToString(" ").lowercase()

    /** Payments by payee. "Netflix" and "Netflix London" are the same one; "A Smith" and "A Jones" aren't. */
    private fun groups(l: List<Pay>): List<List<Pay>> {
        val g = l.groupBy { key(it.what) }; val alone = g.keys.filter { ' ' !in it && it.length > 3 }.toSet()
        return g.entries.groupBy { e -> e.key.substringBefore(' ').takeIf { it in alone } ?: e.key }.values.map { v -> v.sortedBy { it.key.length }.flatMap { it.value } }
    }

    /** Everything worth knowing in a statement, as facts for the AI to explain. [kind]: name and direction → a kind of spending. */
    fun tell(s: Statement, kind: (String, Boolean) -> String): String = buildString {
        val out = s.pays.filter { it.out == true }; val inn = s.pays.filter { it.out == false }; val dunno = s.pays.filter { it.out == null }; val c = s.sign
        append("FIGURES WORKED OUT BY THE PHONE from every payment in this statement. Use them exactly as they are; don't add up anything yourself.\n")
        append("Period: ${s.pays.minOf { it.date }} to ${s.pays.maxOf { it.date }}, ${s.pays.size} payments\n")
        append("Money out: ${f(out.sum(), c)} (${out.size})\nMoney in: ${f(inn.sum(), c)} (${inn.size})\nDifference: ${f(inn.sum() - out.sum(), c)}\n")
        if (s.opening != null || s.closing != null) append("Balance: ${s.opening?.let { f(it, c) } ?: "?"} at the start, ${s.closing?.let { f(it, c) } ?: "?"} at the end\n")
        append(when {
            s.wrong.isNotEmpty() -> "CHECK FAILED: the payments don't match the bank's own balance in ${s.wrong.size} place${if (s.wrong.size == 1) "" else "s"} (right in ${s.checked}). Some lines may be misread or missing. " +
                "SAY THIS to the user before the figures. First ones: ${s.wrong.take(4).joinToString("; ")}\n"
            s.checked > 0 -> "Check: PASSED, the payments match the bank's own balance in all ${s.checked} places it could be compared.\n"
            else -> "Check: not possible, because no running balance was found. Say that the totals aren't checked against the bank's balance.\n"
        })
        if (s.guessed) append("Direction taken from the plus and minus signs.\n")
        if (dunno.isNotEmpty()) append("Left out of the totals, direction unclear: ${dunno.size} payments, ${f(dunno.sum(), c)}: ${dunno.take(5).joinToString("; ") { "${it.date} ${it.what.take(40)} ${f(it.amount, c)}" }}\n")
        if (s.unread.isNotEmpty()) append("Lines that couldn't be read (${s.unread.size}): ${s.unread.take(4).joinToString("; ") { it.take(90) }}\n")

        val months = s.pays.groupBy { it.date.toString().take(7) }.toSortedMap()
        if (months.size > 1) {
            append("\nBY MONTH (out / in)\n")
            months.forEach { (m, l) -> append("$m: ${f(l.filter { it.out == true }.sum(), c)} / ${f(l.filter { it.out == false }.sum(), c)}\n") }
        }
        if (out.isNotEmpty()) {
            append("\nMONEY OUT BY KIND (sorted by the phone from the names; say so if one looks wrong)\n")
            out.groupBy { kind(it.what, true) }.toList().sortedByDescending { it.second.sum() }.forEach { (k, l) ->
                append("$k: ${f(l.sum(), c)} (${l.size}), mostly ${groups(l).sortedByDescending { it.sum() }.take(3).joinToString(", ") { payee(it[0].what) }}\n")
            }
            append("\nWHERE MOST WENT\n")
            groups(out).sortedByDescending { it.sum() }.take(12).forEach { l -> append("${payee(l[0].what)}: ${f(l.sum(), c)} in ${l.size}\n") }
            append("\nBIGGEST PAYMENTS OUT\n")
            out.sortedByDescending { it.amount }.take(8).forEach { append("${it.date} ${it.what.take(60)}: ${f(it.amount, c)}\n") }
        }
        if (inn.isNotEmpty()) {
            append("\nMONEY IN FROM\n")
            groups(inn).sortedByDescending { it.sum() }.take(8).forEach { l -> append("${payee(l[0].what)}: ${f(l.sum(), c)} in ${l.size}\n") }
        }
        val regular = regular(out)
        if (regular.isNotEmpty()) {
            append("\nLOOKS REGULAR (subscriptions, bills)\n")
            regular.take(20).forEach { l -> append("${payee(l[0].what)}: about ${f(l.last().amount, c)}, ${l.size} times, last ${l.last().date}\n") }
        }
        val odd = ArrayList<String>()
        out.groupBy { Triple(it.date, key(it.what), it.amount) }.filter { it.value.size > 1 }.forEach { (k, l) -> odd += "charged ${l.size} times on ${k.first}: ${payee(l[0].what)} ${f(k.third, c)}" }
        groups(out).filter { it.size >= 4 }.forEach { l ->
            val mid = l.map { it.amount }.sorted()[l.size / 2]
            l.filter { it.amount > mid * BigDecimal(4) && it.amount > BigDecimal(30) }.forEach { odd += "much more than usual: ${it.date} ${payee(it.what)} ${f(it.amount, c)} (usually about ${f(mid, c)})" }
        }
        out.filter { Regex("\\b(fees?|charges?|interest|overdraft|unpaid|returned|penalty)\\b", RegexOption.IGNORE_CASE).containsMatchIn(it.what) }.forEach { odd += "bank charge: ${it.date} ${it.what.take(50)} ${f(it.amount, c)}" }
        if (odd.isNotEmpty()) append("\nWORTH A LOOK\n").append(odd.take(12).joinToString("\n")).append('\n')
        append("\nFor any other sum or list from it (one shop, one week, by day), use document_figures; never work it out yourself.")
    }

    fun brief(s: Statement): String {
        val c = s.sign; fun sum(o: Boolean) = f(s.pays.filter { it.out == o }.sum(), c)
        return "${s.pays.minOf { it.date }} to ${s.pays.maxOf { it.date }}, out ${sum(true)}, in ${sum(false)}" + (s.closing?.let { ", balance at the end ${f(it, c)}" } ?: "") +
            when { s.wrong.isNotEmpty() -> ", CHECK FAILED in ${s.wrong.size} places"; s.checked > 0 -> ", checked against the bank's balance"; else -> ", not checked (no running balance)" }
    }

    class Joined(val all: Statement, val notes: List<String>)

    /** Several statements as one. Payments that stand in two of them (overlapping periods) count once. */
    fun join(l: List<Pair<String, Statement>>): Joined {
        val s = l.sortedBy { (_, q) -> q.pays.minOf { it.date } }; val notes = ArrayList<String>()
        val have = HashMap<List<Any?>, Int>(); val pays = ArrayList<Pay>(); var twice = 0
        for ((_, q) in s) {
            val mine = HashMap<List<Any?>, Int>()
            for (p in q.pays) {
                val k = listOf(p.date, key(p.what), p.amount.stripTrailingZeros(), p.out, p.balance?.stripTrailingZeros()); val n = (mine[k] ?: 0) + 1; mine[k] = n
                if (n > (have[k] ?: 0)) { have[k] = n; pays += p } else twice++
            }
        }
        if (twice > 0) notes += "$twice payments stood in more than one statement and were counted once."
        var follows = true
        for ((a, b) in s.zipWithNext()) {
            val x = a.second.closing; val y = b.second.opening
            if (x != null && y != null && x.compareTo(y) != 0 && twice == 0) { follows = false; notes += "\"${b.first}\" doesn't start with the balance that \"${a.first}\" ends with: a statement in between is missing, or they are different accounts (then transfers between the user's own accounts count as money out and in). Say so." }
        }
        if (s.map { it.second.sign }.filter { it.isNotEmpty() }.distinct().size > 1) notes += "The statements are in different currencies, so the totals together mean nothing. Report each one by itself."
        val q = s.map { it.second }
        return Joined(Statement(pays.sortedBy { it.date }, if (follows) q.first().opening else null, if (follows) q.maxByOrNull { z -> z.pays.maxOf { it.date } }!!.closing else null,
            q.sumOf { it.checked }, q.flatMap { it.wrong }, q.flatMap { it.unread }, q.first().sign, q.any { it.guessed }), notes)
    }

    private fun regular(out: List<Pay>) = groups(out).map { l -> l.sortedBy { it.date } }.filter { l ->
        val months = l.map { it.date.toString().take(7) }.distinct().size
        val mid = l.map { it.amount }.sorted()[l.size / 2]
        months >= 2 && l.size <= months + 1 && l.all { (it.amount - mid).abs() <= mid * BigDecimal("0.15") } &&
            l.zipWithNext { a, b -> ChronoUnit.DAYS.between(a.date, b.date) }.all { it in 24..100 }
    }.sortedByDescending { it.last().amount }

    // ---------------------------------------------------------------- any table

    /** A statement as a plain table, so that every question can be asked of it. */
    fun asTable(s: Statement, kind: (String, Boolean) -> String) = Table("payments", listOf(listOf("Date", "Description", "Payee", "Kind", "Money out", "Money in", "Balance")) + s.pays.map { p ->
        listOf(p.date.toString(), p.what, payee(p.what), kind(p.what, p.out == true), if (p.out == true) p.amount.toPlainString() else "", if (p.out == false) p.amount.toPlainString() else "", p.balance?.toPlainString() ?: "")
    })

    /** Where a table's headings are: the first of the top rows that is nearly full and holds no numbers, or -1. */
    fun headRow(t: Table): Int {
        val w = t.rows.maxOf { r -> r.count { it.isNotBlank() } }
        return t.rows.take(15).indexOfFirst { r -> r.count { it.isNotBlank() } >= max(2, w * 6 / 10) && r.none { value(it) != null && !Regex("^(19|20)\\d\\d$").matches(it.trim()) } && r.none { date(it) != null } }
    }

    private class Grid(val names: List<String>, val rows: List<List<String>>)
    private fun grid(t: Table): Grid {
        val h = headRow(t); val w = t.rows.maxOf { it.size }
        val names = (0 until w).map { i -> (if (h >= 0) t.rows[h].getOrElse(i) { "" } else "").ifBlank { "column ${i + 1}" } }
        return Grid(names, t.rows.drop(h + 1))
    }
    private val TOTAL = Regex("^(sub|grand)?[ -]?totals?\\b", RegexOption.IGNORE_CASE)
    private fun isTotal(r: List<String>) = r.firstOrNull { it.isNotBlank() }?.let { TOTAL.containsMatchIn(it.trim()) } == true

    /** What the tables hold: size, columns, and the sum, average, lowest and highest of each column of numbers. "" if there are none. */
    fun describe(tables: List<Table>): String {
        val big = tables.filter { it.rows.size >= 4 }.sortedByDescending { it.rows.size }.take(12)
        val told = big.mapNotNull { t ->
            val g = grid(t); val rows = g.rows.filterNot { isTotal(it) }
            if (rows.size < 3) return@mapNotNull null
            val lines = g.names.indices.mapNotNull { i ->
                val filled = rows.map { it.getOrElse(i) { "" } }.filter { it.isNotBlank() }; val v = filled.mapNotNull { value(it) }
                if (v.size < 3 || v.size * 10 < filled.size * 8 || Regex("\\b(year|id|no|number|phone|code|ref)\\b", RegexOption.IGNORE_CASE).containsMatchIn(g.names[i]) || filled.all { Regex("^(19|20)\\d\\d$|^0\\d+$").matches(it.trim()) }) return@mapNotNull null
                val percent = filled.any { it.trim().endsWith("%") }; val s = v.fold(BigDecimal.ZERO, BigDecimal::add)
                "  ${g.names[i]}: ${if (percent) "" else "total ${short(s)}, "}average ${short(s.divide(BigDecimal(v.size), MathContext(12)))}, lowest ${short(v.min())}, highest ${short(v.max())} (${v.size} numbers)"
            }
            "Table \"${t.name}\": ${rows.size} rows. Columns: ${g.names.joinToString(", ") { it.take(30) }.take(500)}" + (if (lines.isEmpty()) "" else "\n" + lines.joinToString("\n"))
        }
        if (told.isEmpty()) return ""
        return "FIGURES WORKED OUT BY THE PHONE (rows called \"total\" are left out). Use them as they are, and use document_figures for any other sum, count or list; never add up a table yourself.\n" + told.joinToString("\n") + "\n"
    }

    private fun short(v: BigDecimal): String = v.setScale(if (v.abs() < BigDecimal.ONE) 4 else 2, RoundingMode.HALF_UP).stripTrailingZeros().let { if (it.scale() < 0) it.setScale(0) else it }.let { x ->
        val a = x.abs().toPlainString(); val dot = a.indexOf('.').let { if (it < 0) a.length else it }
        (if (x.signum() < 0) "-" else "") + a.substring(0, dot).reversed().chunked(3).joinToString(",").reversed() + a.substring(dot)
    }

    /** What to look for in a table; everything may be left out. */
    class Ask(val table: String = "", val contains: String = "", val column: String = "", val by: String = "", val from: String = "", val to: String = "", val least: Double? = null, val most: Double? = null, val list: Int = 0)

    /** Counts, adds up, groups or lists rows of a table. */
    fun ask(tables: List<Table>, q: Ask): String {
        if (tables.isEmpty()) return "This document has no tables or lists with columns."
        val t = if (q.table.isBlank()) tables.maxByOrNull { it.rows.size }!! else tables.firstOrNull { it.name.equals(q.table.trim(), true) } ?: tables.firstOrNull { it.name.contains(q.table.trim(), true) }
            ?: return "There's no table called \"${q.table}\". The tables: ${tables.take(30).joinToString { it.name }}"
        val g = grid(t)
        fun col(n: String): Int? {
            val s = n.trim().lowercase(); if (s.isEmpty()) return null
            return g.names.indexOfFirst { it.lowercase() == s }.takeIf { it >= 0 } ?: g.names.indexOfFirst { s in it.lowercase() }.takeIf { it >= 0 } ?: g.names.indexOfFirst { it.isNotBlank() && it.lowercase() in s }.takeIf { it >= 0 }
        }
        val days = g.names.indices.maxByOrNull { i -> g.rows.take(200).count { date(it.getOrElse(i) { "" }) != null } }?.takeIf { i -> g.rows.take(200).any { date(it.getOrElse(i) { "" }) != null } }
        val numeric = g.names.indices.filter { i -> val v = g.rows.map { it.getOrElse(i) { "" } }.filter { it.isNotBlank() }; v.size >= 1 && v.count { value(it) != null } * 10 >= v.size * 8 && i != days }
        val wanted = if (q.column.isBlank()) null else col(q.column) ?: return "There's no column \"${q.column}\". The columns: ${g.names.joinToString()}"
        val group = q.by.trim().lowercase(); val month = Regex("^(month|week|day|year)$").matches(group)
        val byCol = if (group.isBlank() || month) null else col(q.by) ?: return "There's no column \"${q.by}\" to group by. The columns: ${g.names.joinToString()}, or day, week, month, year."
        if ((month || q.from.isNotBlank() || q.to.isNotBlank()) && days == null) return "No column with full dates was found, so this can't be sorted by time. The columns: ${g.names.joinToString()}"
        val from = date(q.from); val to = date(q.to)
        if ((q.from.isNotBlank() && from == null) || (q.to.isNotBlank() && to == null)) return "Dates must look like 2026-03-01."
        val words = q.contains.split(Regex("\\s+OR\\s+|,")).map { it.trim() }.filter { it.isNotEmpty() }
        val sums = listOfNotNull(wanted).ifEmpty { numeric.filterNot { g.names[it].contains("balance", true) } }
        val rows = g.rows.filterNot { isTotal(it) }.filter { r ->
            (words.isEmpty() || r.joinToString(" ").let { all -> words.any { all.contains(it, true) } }) &&
                (from == null && to == null || date(r.getOrElse(days!!) { "" })?.let { d -> (from == null || d >= from) && (to == null || d <= to) } == true) &&
                (q.least == null && q.most == null || sums.any { i -> value(r.getOrElse(i) { "" })?.toDouble()?.let { v -> (q.least == null || v >= q.least) && (q.most == null || v <= q.most) } == true })
        }
        fun total(l: List<List<String>>, i: Int) = l.mapNotNull { value(it.getOrElse(i) { "" }) }
        fun line(l: List<List<String>>) = sums.mapNotNull { i -> total(l, i).takeIf { it.isNotEmpty() }?.let { v -> "${g.names[i]} ${short(v.fold(BigDecimal.ZERO, BigDecimal::add))}" } }.joinToString(", ")
        return buildString {
            append("From \"${t.name}\", worked out by the phone: ${rows.size} of ${g.rows.size} rows${if (words.isEmpty()) "" else " with " + words.joinToString(" or ") { "\"$it\"" }}${if (from != null || to != null) " (${from ?: "start"} to ${to ?: "end"})" else ""}\n")
            sums.forEach { i -> total(rows, i).takeIf { it.isNotEmpty() }?.let { v -> val s = v.fold(BigDecimal.ZERO, BigDecimal::add); append("${g.names[i]}: total ${short(s)}, average ${short(s.divide(BigDecimal(v.size), MathContext(12)))}, lowest ${short(v.min())}, highest ${short(v.max())} (${v.size})\n") } }
            if (group.isNotEmpty()) {
                val parts = rows.groupBy { r ->
                    if (byCol != null) r.getOrElse(byCol) { "" }.ifBlank { "(empty)" } else date(r.getOrElse(days!!) { "" })?.let { d ->
                        when (group) { "month" -> d.toString().take(7); "year" -> d.year.toString(); "week" -> "week of " + d.minusDays(d.dayOfWeek.value - 1L); else -> d.toString() }
                    } ?: "(no date)"
                }
                append("\nBY ${q.by.uppercase()} (${parts.size})\n")
                (if (month) parts.toSortedMap().toList() else parts.toList().sortedByDescending { (_, l) -> sums.firstOrNull { total(l, it).isNotEmpty() }?.let { i -> total(l, i).sumOf { it.toDouble() } } ?: l.size.toDouble() })
                    .take(80).forEach { (k, l) -> append("${k.take(60)}: ${l.size} row${if (l.size == 1) "" else "s"}${line(l).let { if (it.isEmpty()) "" else ", $it" }}\n") }
                if (parts.size > 80) append("(${parts.size - 80} more not shown)\n")
            }
            val n = if (q.list > 0) q.list.coerceAtMost(150) else if (group.isEmpty() && rows.size <= 25) 25 else 0
            if (n > 0 && rows.isNotEmpty()) {
                append("\nROWS\n").append(g.names.joinToString(" | ")).append('\n')
                rows.take(n).forEach { append(Layout.line(it)).append('\n') }
                if (rows.size > n) append("(${rows.size - n} more not shown)\n")
            }
        }.trim()
    }

    // ---------------------------------------------------------------- a sum in words

    /** Works out "(1200 - 350.5) * 12 / 100" exactly; null if it isn't a sum. "15% of 80" and "80 + 20%" work too. */
    fun work(sum: String): String? = runCatching {
        val s = sum.lowercase().replace(Regex("(?<=\\d),(?=\\d{3})"), "").replace('×', '*').replace('÷', '/').replace(Regex("(?<=[\\d) ])x(?=[\\d( ])"), "*").replace('−', '-').replace(Regex("[£$€₦]"), "")
            .replace(Regex("%\\s*of\\b"), "/100*").replace(Regex("\\s+"), "")
        require(s.length in 1..400)
        var i = 0
        class P(val v: BigDecimal, val percent: Boolean)
        lateinit var sumOf: () -> P
        fun atom(): P {
            if (s[i] == '-') { i++; return atom().let { P(it.v.negate(), it.percent) } }
            if (s[i] == '+') { i++; return atom() }
            val v = if (s[i] == '(') { i++; sumOf().v.also { require(s[i] == ')'); i++ } } else { val a = i; while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++; BigDecimal(s.substring(a, i)) }
            if (i < s.length && s[i] == '%') { i++; return P(v.divide(BigDecimal(100)), true) }
            return P(v, false)
        }
        fun power(): P { val a = atom(); if (i < s.length && s[i] == '^') { i++; val n = power().v.intValueExact(); require(n in 0..200); return P(a.v.pow(n, MathContext.DECIMAL128), false) }; return a }
        fun times(): P {
            var a = power()
            while (i < s.length && s[i] in "*/") { val o = s[i++]; val b = power(); a = P(if (o == '*') a.v.multiply(b.v, MathContext.DECIMAL128) else a.v.divide(b.v, MathContext.DECIMAL128), false) }
            return a
        }
        sumOf = {
            var a = times()
            while (i < s.length && s[i] in "+-") { val o = s[i++]; val b = times(); val v = if (b.percent) a.v.multiply(b.v) else b.v; a = P(if (o == '+') a.v.add(v) else a.v.subtract(v), false) }
            a
        }
        val r = sumOf().v; require(i == s.length)
        r.setScale(8, RoundingMode.HALF_UP).stripTrailingZeros().let { if (it.scale() < 0) it.setScale(0) else it }.toPlainString()
    }.getOrNull()
}
