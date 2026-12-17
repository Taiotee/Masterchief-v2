package com.masterchief.v2.email

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Properties
import javax.mail.Address
import javax.mail.FetchProfile
import javax.mail.Flags
import javax.mail.Folder
import javax.mail.Message
import javax.mail.Multipart
import javax.mail.Part
import javax.mail.Session
import javax.mail.Store
import javax.mail.UIDFolder
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeMessage
import javax.mail.search.AndTerm
import javax.mail.search.BodyTerm
import javax.mail.search.ComparisonTerm
import javax.mail.search.FlagTerm
import javax.mail.search.FromStringTerm
import javax.mail.search.OrTerm
import javax.mail.search.ReceivedDateTerm
import javax.mail.search.SearchTerm
import javax.mail.search.SubjectTerm

/** A mailbox reached over IMAP (read) and SMTP (send) with an app password. */
data class MailConfig(
    val address: String,
    val password: String,
    val imapHost: String,
    val smtpHost: String,
    val smtpPort: Int,
) {
    val isSet get() = address.isNotBlank() && password.isNotBlank() && imapHost.isNotBlank() && smtpHost.isNotBlank()

    /** "Yahoo", "Gmail", or the address's domain. */
    val label: String get() = MailPreset.of(this).takeIf { it != MailPreset.CUSTOM }?.label ?: address.substringAfter('@')

    companion object {
        fun encodeList(list: List<MailConfig>): String = org.json.JSONArray().apply {
            list.forEach {
                put(org.json.JSONObject().put("a", it.address).put("p", it.password).put("i", it.imapHost).put("s", it.smtpHost).put("n", it.smtpPort))
            }
        }.toString()

        fun decodeList(json: String): List<MailConfig> = runCatching {
            val arr = org.json.JSONArray(json)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                MailConfig(o.getString("a"), o.getString("p"), o.getString("i"), o.getString("s"), o.optInt("n", 465))
            }.filter { it.isSet }
        }.getOrDefault(emptyList())
    }
}

enum class MailPreset(val label: String, val imap: String, val smtp: String, val smtpPort: Int, val help: String, val helpUrl: String?) {
    GMAIL(
        "Gmail", "imap.gmail.com", "smtp.gmail.com", 465,
        "Google account → Security → turn on 2-Step Verification, then create an App password (name it Spartan OS) and paste the 16 letters here.",
        "https://myaccount.google.com/apppasswords"
    ),
    YAHOO(
        "Yahoo", "imap.mail.yahoo.com", "smtp.mail.yahoo.com", 465,
        "Yahoo Account security → Generate app password, then paste it here.",
        "https://login.yahoo.com/account/security"
    ),
    ICLOUD(
        "iCloud", "imap.mail.me.com", "smtp.mail.me.com", 587,
        "appleid.apple.com → Sign-In and Security → App-Specific Passwords → create one, then paste it here.",
        "https://appleid.apple.com"
    ),
    CUSTOM("Other", "", "", 465, "Enter your provider's IMAP and SMTP server names (from its help pages) and your password or app password.", null);

    companion object {
        fun forAddress(address: String): MailPreset {
            val d = address.substringAfter('@', "").lowercase()
            return when {
                d == "gmail.com" || d == "googlemail.com" -> GMAIL
                d.startsWith("yahoo.") || d == "ymail.com" || d == "rocketmail.com" -> YAHOO
                d == "icloud.com" || d == "me.com" || d == "mac.com" -> ICLOUD
                else -> CUSTOM
            }
        }

        fun of(c: MailConfig) = entries.firstOrNull { it != CUSTOM && it.imap == c.imapHost } ?: CUSTOM
    }
}

object Mail {

    private val fmt = SimpleDateFormat("EEE d MMM HH:mm", Locale.getDefault())
    private const val TIMEOUT = "25000"

    private fun session(c: MailConfig): Session {
        val p = Properties()
        p["mail.imaps.host"] = c.imapHost
        p["mail.imaps.port"] = "993"
        p["mail.imaps.ssl.enable"] = "true"
        p["mail.imaps.peek"] = "true" // reading never marks mail as read
        p["mail.imaps.connectiontimeout"] = TIMEOUT
        p["mail.imaps.timeout"] = TIMEOUT
        if (c.smtpPort == 465) {
            p["mail.smtp.ssl.enable"] = "true"
        } else {
            p["mail.smtp.starttls.enable"] = "true"
            p["mail.smtp.starttls.required"] = "true"
        }
        p["mail.smtp.host"] = c.smtpHost
        p["mail.smtp.port"] = c.smtpPort.toString()
        p["mail.smtp.auth"] = "true"
        p["mail.smtp.connectiontimeout"] = TIMEOUT
        p["mail.smtp.timeout"] = TIMEOUT
        p["mail.smtp.writetimeout"] = TIMEOUT
        return Session.getInstance(p)
    }

    private fun <T> withInbox(c: MailConfig, write: Boolean = false, block: (Folder, Session) -> T): T {
        com.masterchief.v2.ai.ApiSwitch.require(com.masterchief.v2.ai.ApiSwitch.Api.EMAIL)
        val s = session(c)
        val store: Store = s.getStore("imaps")
        store.connect(c.imapHost, 993, c.address, c.password)
        try {
            val inbox = store.getFolder("INBOX")
            inbox.open(if (write) Folder.READ_WRITE else Folder.READ_ONLY)
            try {
                return block(inbox, s)
            } finally {
                runCatching { inbox.close(false) }
            }
        } finally {
            runCatching { store.close() }
        }
    }

    private fun friendly(e: Exception): String {
        val m = e.message.orEmpty()
        return when {
            "AUTHENTICATIONFAILED" in m || "Invalid credentials" in m || "535" in m || "authentication failed" in m.lowercase() ->
                "Sign-in refused. Check the address and use an APP PASSWORD (not your normal password)."
            "Unknown host" in m || "UnknownHost" in e.javaClass.simpleName -> "Can't reach the mail server: check the server name and your connection."
            else -> m.ifBlank { e.javaClass.simpleName }
        }
    }

    /** Checks both reading and sending. Returns null when everything works, otherwise the problem. */
    suspend fun test(c: MailConfig): String? = withContext(Dispatchers.IO) {
        try {
            withInbox(c) { f, _ -> f.messageCount }
            val t = session(c).getTransport("smtp")
            com.masterchief.v2.ai.ApiSwitch.require(com.masterchief.v2.ai.ApiSwitch.Api.EMAIL)
            t.connect(c.smtpHost, c.smtpPort, c.address, c.password)
            t.close()
            null
        } catch (e: Exception) {
            friendly(e)
        }
    }

    private fun addr(a: Array<Address>?): String = a.orEmpty().joinToString(", ") {
        (it as? InternetAddress)?.let { ia -> if (ia.personal.isNullOrBlank()) ia.address else "${ia.personal} <${ia.address}>" } ?: it.toString()
    }

    /** Lists inbox messages, newest first. */
    suspend fun list(c: MailConfig, limit: Int, query: String?, unreadOnly: Boolean, sinceDays: Int?, idPrefix: String = ""): String = withContext(Dispatchers.IO) {
        try {
            withInbox(c) { f, _ ->
                val n = limit.coerceIn(1, 50)
                val terms = mutableListOf<SearchTerm>()
                if (!query.isNullOrBlank()) terms += OrTerm(arrayOf(SubjectTerm(query), FromStringTerm(query), BodyTerm(query)))
                if (unreadOnly) terms += FlagTerm(Flags(Flags.Flag.SEEN), false)
                if (sinceDays != null) terms += ReceivedDateTerm(ComparisonTerm.GE, Date(System.currentTimeMillis() - sinceDays * 86_400_000L))
                val total = f.messageCount
                val msgs: Array<Message> = when {
                    total == 0 -> emptyArray()
                    terms.isEmpty() -> f.getMessages(maxOf(1, total - n + 1), total)
                    else -> f.search(if (terms.size == 1) terms[0] else AndTerm(terms.toTypedArray())).let { it.copyOfRange(maxOf(0, it.size - n), it.size) }
                }
                if (msgs.isEmpty()) return@withInbox "No matching emails."
                f.fetch(msgs, FetchProfile().apply { add(FetchProfile.Item.ENVELOPE); add(FetchProfile.Item.FLAGS); add(UIDFolder.FetchProfileItem.UID) })
                val uf = f as UIDFolder
                msgs.reversed().joinToString("\n") { m ->
                    val unread = !m.isSet(Flags.Flag.SEEN)
                    "[email $idPrefix${uf.getUID(m)}] ${m.receivedDate?.let(fmt::format) ?: ""} · From: ${addr(m.from)} · Subject: ${m.subject ?: "(no subject)"}" +
                        if (unread) " (unread)" else ""
                }
            }
        } catch (e: Exception) {
            "Email error: ${friendly(e)}"
        }
    }

    private fun text(p: Part): String? = when {
        p.isMimeType("text/plain") -> p.content as? String
        p.isMimeType("text/html") -> (p.content as? String)?.let(::stripHtml)
        p.isMimeType("multipart/alternative") -> {
            val mp = p.content as Multipart
            val parts = (0 until mp.count).map { mp.getBodyPart(it) }
            (parts.firstOrNull { it.isMimeType("text/plain") } ?: parts.lastOrNull())?.let(::text)
        }
        p.isMimeType("multipart/*") -> {
            val mp = p.content as Multipart
            (0 until mp.count).mapNotNull { i ->
                val bp = mp.getBodyPart(i)
                if (Part.ATTACHMENT.equals(bp.disposition, true)) "[attachment: ${bp.fileName}]" else text(bp)
            }.joinToString("\n")
        }
        p.isMimeType("message/rfc822") -> (p.content as? Part)?.let(::text)
        else -> null
    }

    private fun stripHtml(html: String): String = html
        .replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
        .replace(Regex("(?i)<br\\s*/?>|</p>|</div>|</tr>"), "\n")
        .replace(Regex("<[^>]+>"), " ")
        .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
        .replace(Regex("[ \\t]+"), " ")
        .replace(Regex("\\n\\s*\\n+"), "\n\n")
        .trim()

    /** Full text of one email. */
    suspend fun read(c: MailConfig, uid: Long): String = withContext(Dispatchers.IO) {
        try {
            withInbox(c) { f, _ ->
                val m = (f as UIDFolder).getMessageByUID(uid) ?: return@withInbox "No email with id $uid."
                val body = runCatching { text(m) }.getOrNull().orEmpty().trim()
                buildString {
                    appendLine("From: ${addr(m.from)}")
                    appendLine("To: ${addr(m.getRecipients(Message.RecipientType.TO))}")
                    m.getRecipients(Message.RecipientType.CC)?.let { appendLine("Cc: ${addr(it)}") }
                    appendLine("Date: ${m.receivedDate?.let(fmt::format) ?: ""}")
                    appendLine("Subject: ${m.subject ?: "(no subject)"}")
                    appendLine()
                    append(body.take(8000).ifBlank { "(no readable text)" })
                }
            }
        } catch (e: Exception) {
            "Email error: ${friendly(e)}"
        }
    }

    /** One-line description of an email for the approval card. */
    suspend fun describe(c: MailConfig, uid: Long): String? = withContext(Dispatchers.IO) {
        runCatching {
            withInbox(c) { f, _ -> (f as UIDFolder).getMessageByUID(uid)?.let { "${addr(it.from)} — ${it.subject ?: "(no subject)"}" } }
        }.getOrNull()
    }

    /** Sends a new email, or replies to inbox message [replyUid] (threaded, "Re:" subject). */
    suspend fun send(c: MailConfig, to: String?, subject: String?, body: String, replyUid: Long?, replyAll: Boolean = false): String = withContext(Dispatchers.IO) {
        try {
            val msg: MimeMessage = if (replyUid != null) {
                withInbox(c) { f, _ ->
                    val orig = (f as UIDFolder).getMessageByUID(replyUid) ?: throw IllegalStateException("Original email not found")
                    (orig.reply(replyAll) as MimeMessage).also { r ->
                        r.setFrom(InternetAddress(c.address))
                        r.setText(body, "utf-8")
                        r.saveChanges()
                    }
                }
            } else {
                MimeMessage(session(c)).apply {
                    setFrom(InternetAddress(c.address))
                    setRecipients(Message.RecipientType.TO, InternetAddress.parse(to ?: throw IllegalArgumentException("No recipient")))
                    setSubject(subject ?: "", "utf-8")
                    setText(body, "utf-8")
                    sentDate = Date()
                    saveChanges()
                }
            }
            val t = session(c).getTransport("smtp")
            com.masterchief.v2.ai.ApiSwitch.require(com.masterchief.v2.ai.ApiSwitch.Api.EMAIL)
            t.connect(c.smtpHost, c.smtpPort, c.address, c.password)
            try {
                t.sendMessage(msg, msg.allRecipients)
            } finally {
                runCatching { t.close() }
            }
            "Sent to ${addr(msg.getRecipients(Message.RecipientType.TO))}."
        } catch (e: Exception) {
            "Not sent: ${friendly(e)}"
        }
    }
}
