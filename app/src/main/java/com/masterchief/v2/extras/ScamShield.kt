package com.masterchief.v2.extras

import android.content.Context
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.ai.ChatMessage
import com.masterchief.v2.ai.Role
import com.masterchief.v2.phone.NotificationItem
import com.masterchief.v2.sound.Sfx
import com.masterchief.v2.update.Brain
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Scam shield: checks incoming texts, chats and emails for phishing links, fake bank alerts, prize and
 * "wrong transfer" scams, and asks for codes. Rules run on the phone; only borderline messages with a
 * link are shown to the quick AI for a second opinion.
 */
object ScamShield {

    data class Verdict(val score: Int, val reasons: List<String>) {
        val scam get() = score >= 4
        val suspicious get() = score in 2..3
    }

    private val urlRe = Regex("(https?://|www\\.)[^\\s]+|\\b[a-z0-9-]+\\.(?:[a-z]{2,10})(?:/[^\\s]*)?", RegexOption.IGNORE_CASE)
    private val shorteners = setOf("bit.ly", "tinyurl.com", "t.co", "cutt.ly", "rb.gy", "is.gd", "shorturl.at", "tiny.cc", "s.id", "ow.ly", "rebrand.ly", "t.ly", "shorturl.asia", "goo.su", "v.gd")
    private val badTlds = setOf("xyz", "top", "click", "live", "icu", "buzz", "rest", "monster", "cfd", "sbs", "cyou", "quest", "loan", "work", "zip", "mov", "tk", "ml", "ga", "cf", "gq")
    private val brands = mapOf(
        "gtbank" to "gtbank.com", "accessbank" to "accessbankplc.com", "firstbank" to "firstbanknigeria.com", "zenith" to "zenithbank.com",
        "uba" to "ubagroup.com", "opay" to "opayweb.com", "kuda" to "kuda.com", "moniepoint" to "moniepoint.com", "palmpay" to "palmpay.com",
        "paypal" to "paypal.com", "apple" to "apple.com", "icloud" to "icloud.com", "google" to "google.com", "amazon" to "amazon.com",
        "microsoft" to "microsoft.com", "netflix" to "netflix.com", "dhl" to "dhl.com", "whatsapp" to "whatsapp.com", "facebook" to "facebook.com",
        "instagram" to "instagram.com", "binance" to "binance.com", "coinbase" to "coinbase.com", "phantom" to "phantom.app", "solana" to "solana.com",
        "jumia" to "jumia.com.ng", "mtn" to "mtn.ng", "airtel" to "airtel.com.ng",
    )
    private val phrases = listOf(
        "verify your account" to 2, "account (has been |is |will be )?(suspended|blocked|restricted|locked|deactivated)" to 3,
        "update your (bvn|nin|details|kyc)" to 3, "confirm your (details|identity|account)" to 2, "unusual (activity|sign.?in)" to 1,
        "you (have )?won" to 3, "claim your (prize|reward|gift)" to 3, "congratulations" to 1, "gift card" to 2,
        "(send|share|give|tell) (me )?(your |the )?(otp|pin|code|password|cvv)" to 4, "do not share.{0,40}(otp|code)" to -2,
        "wrong(ly)? (transfer|sent)|sent .{0,30} by mistake|please (refund|return|reverse) (it|the money)" to 3,
        "(double|triple) your (money|crypto|investment)|guaranteed (return|profit)" to 4,
        "(?<!never )(?<!not )(?<!n't )(enter|share|send|submit|type|import|provide|give).{0,20}(seed phrase|recovery phrase|secret phrase|private key)|connect your wallet|validate your wallet" to 4,
        "(seed|recovery|secret) phrase|private key" to 1,
        "(never|don't|do not|won't|will never) (share|give|send|ask (you )?for).{0,30}(phrase|private key|otp|pin|password)" to -3,
        "customs (fee|charge)|delivery (failed|on hold).{0,40}(pay|fee)" to 3, "registration fee|pay .{0,20} to (start|get) the job" to 3,
        "within 24 ?hours|immediately or|final (notice|warning)" to 1, "urgent" to 1, "kindly" to 1, "dear (customer|user|valued)" to 1,
        "loan (approved|qualified)|you qualify for a loan" to 2, "investment (plan|opportunity).{0,40}(daily|weekly) (profit|return)" to 3,
    ).map { Regex(it.first, RegexOption.IGNORE_CASE) to it.second }

    fun check(text: String, sender: String = ""): Verdict {
        var score = 0
        val reasons = mutableListOf<String>()
        val extra = Brain.scamPhrases()
        (phrases + extra.mapNotNull { p -> runCatching { Regex(p, RegexOption.IGNORE_CASE) to 3 }.getOrNull() }).forEach { (re, w) ->
            re.find(text)?.let { m -> score += w; if (w > 0) reasons += "“${m.value.take(40)}”" }
        }
        val urls = urlRe.findAll(text).map { it.value.lowercase().removePrefix("http://").removePrefix("https://").removePrefix("www.") }.toList()
        for (u in urls) {
            val host = u.substringBefore('/').substringBefore('?')
            if (host.count { it == '.' } == 0) continue
            val tld = host.substringAfterLast('.')
            when {
                shorteners.any { host == it } -> { score += 2; reasons += "a shortened link ($host) hides where it goes" }
                Regex("^\\d+\\.\\d+\\.\\d+\\.\\d+$").matches(host) -> { score += 3; reasons += "a link to a bare IP address" }
                host.startsWith("xn--") || host.contains(".xn--") -> { score += 3; reasons += "a disguised (punycode) web address" }
                tld in badTlds -> { score += 2; reasons += "a link on a cheap throwaway domain (.$tld)" }
                host in Brain.badDomains() -> { score += 5; reasons += "a known scam site ($host)" }
            }
            val lookalike = host.replace('0', 'o').replace('1', 'l').replace('3', 'e').replace('5', 's')
            brands.forEach { (brand, official) ->
                val tokens = lookalike.split('.', '-')
                val hit = tokens.dropLast(1).any { t -> if (brand.length <= 3) t == brand else t.contains(brand) }
                if (hit && !host.endsWith(official) && !host.endsWith(official.substringBefore('.') + ".com")) {
                    score += 3; reasons += "pretends to be $brand but the link goes to $host"
                }
            }
        }
        if (urls.isNotEmpty() && score > 0) score += 1
        // A "bank" writing from an ordinary mobile number.
        if (sender.count { it.isDigit() } >= 10 && Regex("\\b(bank|account|debit|credit|bvn)\\b", RegexOption.IGNORE_CASE).containsMatchIn(text) && urls.isNotEmpty()) {
            score += 2; reasons += "a bank message from a personal phone number"
        }
        return Verdict(score, reasons.distinct().take(4))
    }

    fun on(c: Context) = c.getSharedPreferences("scam", 0).getBoolean("on", true)
    fun setOn(c: Context, v: Boolean) = c.getSharedPreferences("scam", 0).edit().putBoolean("on", v).apply()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val warned = java.util.Collections.synchronizedSet(mutableSetOf<Int>())

    /** Incoming notification from a messaging/SMS/email app: warn if it looks like a scam. */
    fun onNotification(c: Context, item: NotificationItem) {
        if (!on(c) || item.pkg == c.packageName) return
        val messaging = item.canReply || Regex("mms|messag|sms|mail|gm|whatsapp|telegram|w4b|instagram|facebook.orca|truecaller").containsMatchIn(item.pkg)
        if (!messaging) return
        val text = item.title + "\n" + item.text
        if (!warned.add(text.hashCode())) return
        val v = check(text, item.title)
        when {
            v.scam -> warn(c, item, v.reasons)
            v.suspicious && urlRe.containsMatchIn(text) -> scope.launch { if (secondOpinion(text)) warn(c, item, v.reasons + "Cortana's read: this looks like a scam") }
        }
    }

    private suspend fun secondOpinion(text: String): Boolean = runCatching {
        SpartanApp.instance.router.chat(
            Role.QUICK,
            "You are a scam detector for a phone user (often in Nigeria). Reply only SCAM or SAFE.",
            listOf(ChatMessage(true, text.take(800))),
        ).text.trim().uppercase().startsWith("SCAM")
    }.getOrDefault(false)

    private fun warn(c: Context, item: NotificationItem, reasons: List<String>) {
        Medals.award(c, "shield_up")
        com.masterchief.v2.finance.MoneyWatch.notify(
            c, "⚠ Possible scam — ${item.app}: ${item.title}".take(80),
            "Don't tap its links, call back, or share any code or PIN. Why: ${reasons.joinToString("; ")}.",
            52000 + (item.key.hashCode() and 0xFFF), Sfx.ERROR,
            ask = "Is this message a scam? From ${item.title} on ${item.app}: ${item.text.take(400)}",
            channel = "scam", channelName = "Scam warnings",
        )
    }

    fun explain(text: String): String {
        val v = check(text)
        return "SCAM CHECK (rules): score ${v.score} — " + when {
            v.scam -> "LIKELY SCAM"
            v.suspicious -> "SUSPICIOUS"
            else -> "no strong scam signs"
        } + (if (v.reasons.isNotEmpty()) ". Signs: ${v.reasons.joinToString("; ")}" else "") +
            ". Combine this with your own judgement of the message and tell the user plainly what to do."
    }
}
