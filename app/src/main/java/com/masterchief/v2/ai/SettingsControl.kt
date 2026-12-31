package com.masterchief.v2.ai

import android.content.Context
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.auto.AutoPrefs
import com.masterchief.v2.ui.screens.SysPanel

/**
 * The Spartan OS settings Cortana may change by herself (change_setting), each with Undo.
 *
 * Only comfort settings are here. Anything that protects the user — app lock, fingerprint to send,
 * ask-before-sending, answer-only-my-voice (off), scam shield (off), API keys, email accounts,
 * permissions, automatic file deletion, self-build — is deliberately left out: a misheard voice
 * command, someone else talking to the phone or a trick message must never be able to switch it off.
 * For those she opens the setting (open_setting) and the user changes it.
 */
object SettingsControl {

    /** [read] gives the current value as text; [write] takes "on"/"off" (or the listed values) and returns a note, or null. */
    class Setting(
        val key: String,
        val label: String,
        val panel: SysPanel,
        val values: String = "on, off",
        val read: suspend (Context) -> String,
        val write: suspend (Context, String) -> String?,
    )

    private fun onOff(v: Boolean) = if (v) "on" else "off"
    private fun parse(v: String): Boolean? = when (v.trim().lowercase()) {
        "on", "true", "yes", "enable", "enabled", "1" -> true
        "off", "false", "no", "disable", "disabled", "0" -> false
        else -> null
    }
    private val repo get() = SpartanApp.instance.settings

    private fun bool(
        key: String, label: String, panel: SysPanel,
        get: suspend (Context) -> Boolean,
        set: suspend (Context, Boolean) -> String?,
    ) = Setting(key, label, panel, read = { onOff(get(it)) }, write = { c, v ->
        val b = parse(v) ?: throw IllegalArgumentException("Use on or off.")
        set(c, b)
    })

    private suspend fun voice(change: (com.masterchief.v2.data.VoiceSettings) -> com.masterchief.v2.data.VoiceSettings) {
        val r = repo
        r.setVoice(change(r.current().voice))
    }

    val all: List<Setting> = listOf(
        // ---- Voice
        bool("speak_replies", "Speak replies out loud", SysPanel.VOICE,
            { repo.current().voice.speakReplies }, { _, b -> voice { it.copy(speakReplies = b) }; null }),
        Setting("keep_listening", "Keep listening after a reply (seconds; 0 = off)", SysPanel.VOICE, values = "on, off, or seconds 5-60",
            read = { repo.current().voice.followUpSeconds.toString() },
            write = { _, v ->
                val s = parse(v)?.let { if (it) 15 else 0 } ?: v.trim().filter { it.isDigit() }.toIntOrNull()?.coerceIn(0, 60)
                    ?: throw IllegalArgumentException("Use on, off or a number of seconds.")
                voice { it.copy(followUpSeconds = s) }; null
            }),
        Setting("microphone", "Microphone for voice conversations (the wake word always uses the phone's)", SysPanel.VOICE, values = "phone, bluetooth, auto",
            read = { repo.current().voice.mic },
            write = { c, v ->
                val m = com.masterchief.v2.voice.MicPick.parse(v) ?: throw IllegalArgumentException("Use phone, bluetooth or auto.")
                voice { it.copy(mic = m) }
                if (m == "bluetooth" && com.masterchief.v2.voice.MicRoute.connected(c).isEmpty()) "Saved, but no Bluetooth mic is connected right now, so the phone's is used until one is. It starts with the next conversation."
                else "It starts with the next conversation."
            }),
        bool("talk_over_to_interrupt", "Talk over Cortana/Chief to interrupt", SysPanel.VOICE,
            { repo.current().voice.bargeIn }, { _, b -> voice { it.copy(bargeIn = b) }; null }),
        bool("character_effects", "Character voice effects", SysPanel.VOICE,
            { repo.current().voice.effects }, { _, b -> voice { it.copy(effects = b) }; null }),
        bool("confirm_hands_free", "Show what was heard with a short tap-to-cancel before acting (hands-free)", SysPanel.VOICE,
            { repo.current().voice.confirmHandsFree }, { _, b -> voice { it.copy(confirmHandsFree = b) }; null }),
        bool("wake_word", "Wake word (\"Cortana\")", SysPanel.VOICE,
            { repo.current().voice.wakeWord }, { c, b ->
                voice { it.copy(wakeWord = b) }
                if (b && androidx.core.content.ContextCompat.checkSelfPermission(c, android.Manifest.permission.RECORD_AUDIO) !=
                    android.content.pm.PackageManager.PERMISSION_GRANTED
                ) "Switched on, but it needs microphone permission — the user must allow it in Systems → Voice & sound → Voice." else null
            }),
        bool("new_wake_listener", "New wake word listener, on trial (off = the usual one)", SysPanel.VOICE,
            { repo.current().voice.wakeTrial }, { _, b -> voice { it.copy(wakeTrial = b) }; null }),
        Setting("voice_engine", "Voice engine", SysPanel.VOICE, values = "natural, phone",
            read = { repo.current().voice.engine },
            write = { _, v ->
                val e = v.trim().lowercase().let { if (it.startsWith("nat") || it == "gemini") "natural" else if (it.startsWith("phone") || it == "offline") "phone" else null }
                    ?: throw IllegalArgumentException("Use natural or phone.")
                voice { it.copy(engine = e) }; null
            }),
        // ---- Look & sound
        bool("floating_icons", "Floating Cortana & Chief icons over other apps", SysPanel.INTERFACE,
            { repo.current().overlayOn }, { c, b ->
                repo.setOverlay(b)
                if (b && !android.provider.Settings.canDrawOverlays(c))
                    "Switched on, but Android's \"display over other apps\" permission is off — the user must allow it (Systems → Permissions & startup)."
                else null
            }),
        bool("sound_effects", "Interface sound effects", SysPanel.INTERFACE,
            { repo.current().soundsOn }, { _, b -> repo.setSounds(b); null }),
        bool("boot_sequence", "Animated boot sequence", SysPanel.INTERFACE,
            { repo.current().bootAnimationOn }, { _, b -> repo.setBootAnimation(b); null }),
        // ---- Automations
        bool("proactive_nudges", "Proactive nudges (Cortana speaks up)", SysPanel.AUTO,
            { com.masterchief.v2.auto.Proactive.enabled(it) }, { c, b -> com.masterchief.v2.auto.Proactive.setEnabled(c, b); null }),
        bool("speak_urgent_nudges", "Say urgent nudges out loud", SysPanel.AUTO,
            { com.masterchief.v2.auto.Proactive.speakUrgent(it) }, { c, b -> com.masterchief.v2.auto.Proactive.setSpeakUrgent(c, b); null }),
        bool("cortana_thoughts", "Cortana brings things up by herself, like a friend", SysPanel.AUTO,
            { com.masterchief.v2.memory.Care.on(it) }, { c, b -> com.masterchief.v2.memory.Care.setOn(c, b); null }),
        bool("cortana_thoughts_email", "Let her look at booking and plan emails for that", SysPanel.AUTO,
            { com.masterchief.v2.memory.Care.email(it) }, { c, b -> com.masterchief.v2.memory.Care.setEmail(c, b); null }),
        bool("cortana_thoughts_area", "Let her use the part of town you're in for that", SysPanel.AUTO,
            { com.masterchief.v2.memory.Care.area(it) }, { c, b -> com.masterchief.v2.memory.Care.setArea(c, b); if (b && !com.masterchief.v2.phone.Where.always(c)) "Location must also be allowed all the time: Systems → Automations." else null }),
        bool("parking", "Notice when I've parked and watch the time", SysPanel.AUTO,
            { com.masterchief.v2.drive.Parking.on(it) }, { c, b -> com.masterchief.v2.drive.Parking.setOn(c, b)
                if (b && com.masterchief.v2.drive.Parking.missing(c) != null) "It still needs a permission: Systems → Automations → Parking." else null }),
        bool("pocket_vibrate", "Only vibrate in my pocket (don't speak up there)", SysPanel.AUTO,
            { com.masterchief.v2.auto.Pocket.on(it) }, { c, b -> com.masterchief.v2.auto.Pocket.setOn(c, b); null }),
        bool("quiet_on_silent", "Stay quiet on silent (buzz instead of speaking up; spoken questions are still answered out loud)", SysPanel.AUTO,
            { com.masterchief.v2.auto.Pocket.hush(it) }, { c, b -> com.masterchief.v2.auto.Pocket.setHush(c, b); null }),
        bool("buzz_incoming", "Different buzzes for messages, bank alerts and missed calls", SysPanel.AUTO,
            { com.masterchief.v2.auto.Incoming.on(it) }, { c, b -> com.masterchief.v2.auto.Incoming.setOn(c, b); null }),
        bool("morning_briefing", "Daily morning briefing", SysPanel.AUTO,
            { AutoPrefs.briefingOn(it) }, { c, b -> AutoPrefs.setBriefingOn(c, b); null }),
        bool("briefing_aloud", "Read the briefing aloud", SysPanel.AUTO,
            { AutoPrefs.briefingSpeak(it) }, { c, b -> AutoPrefs.setBriefingSpeak(c, b); null }),
        bool("briefing_email", "Email the briefing to me", SysPanel.AUTO,
            { AutoPrefs.briefingEmail(it) }, { c, b -> AutoPrefs.setBriefingEmail(c, b); null }),
        bool("night_mode_every_night", "Night mode every night at bedtime", SysPanel.AUTO,
            { AutoPrefs.nightOn(it) }, { c, b -> AutoPrefs.setNightOn(c, b); null }),
        bool("tidy_notifications", "Notification manager (repeats removed, muted apps to the digest, everything below)", SysPanel.NOTIFY,
            { AutoPrefs.tidyOn(it) }, { c, b -> AutoPrefs.setTidyOn(c, b); null }),
        bool("smart_clear_notifications", "Clear old and low-priority notifications by age and count", SysPanel.NOTIFY,
            { com.masterchief.v2.auto.NotifManager.clearOn(it) }, { c, b -> com.masterchief.v2.auto.NotifManager.setClearOn(c, b); null }),
        bool("bundle_busy_apps", "Bundle a busy app's notifications into one", SysPanel.NOTIFY,
            { com.masterchief.v2.auto.NotifManager.bundleOn(it) }, { c, b -> com.masterchief.v2.auto.NotifManager.setBundleOn(c, b); null }),
        bool("point_out_noisy_apps", "Point out apps whose notifications are never opened", SysPanel.NOTIFY,
            { com.masterchief.v2.auto.NotifManager.adviseOn(it) }, { c, b -> com.masterchief.v2.auto.NotifManager.setAdviseOn(c, b); null }),
        bool("suggest_reminders", "Suggest reminders from messages", SysPanel.NOTIFY,
            { AutoPrefs.smartReminders(it) }, { c, b -> AutoPrefs.setSmartReminders(c, b); null }),
        bool("important_email_alerts", "Important email alerts", SysPanel.EMAIL,
            { repo.current().importantEmailAlerts }, { _, b -> repo.setImportantEmailAlerts(b); null }),
        // ---- Memory
        bool("share_chats", "Share recent chats and Web page searches between Cortana and Chief", SysPanel.MEMORY,
            { com.masterchief.v2.conversation.Conversation.sharing(it) }, { c, b -> com.masterchief.v2.conversation.Conversation.setSharing(c, b); null }),
        // ---- Connections
        bool("web_search", "Web search & online answers", SysPanel.CONNECTIONS,
            { ApiSwitch.on(ApiSwitch.Api.WEB) }, { _, b -> ApiSwitch.set(ApiSwitch.Api.WEB, b); null }),
    )

    fun find(key: String?): Setting? {
        val k = key?.trim()?.lowercase()?.replace(' ', '_')?.replace('-', '_') ?: return null
        return all.firstOrNull { it.key == k } ?: all.firstOrNull { it.label.lowercase().replace(' ', '_').contains(k) }
    }

    /** The list Cortana sees in the tool description. */
    fun catalogue(): String = all.joinToString("\n") { "- ${it.key}: ${it.label} [${it.values}]" }

    // ---------------- changes made during the current reply, for its Undo button

    private val made = mutableListOf<Pair<String, String>>()

    /** Changes one setting; returns the result text for the model and remembers the old value for Undo. */
    suspend fun change(context: Context, key: String?, value: String?): String {
        val s = find(key) ?: return "That setting can't be changed by Cortana. If it protects the user (locks, fingerprint, " +
            "voice match off, ask before sending, scam shield off, keys, accounts, permissions, auto-delete), use open_setting so they change it themselves. " +
            "Otherwise use find_setting and open_setting."
        val v = value?.takeIf { it.isNotBlank() } ?: return "Missing value (${s.values})."
        val before = s.read(context)
        val note = try { s.write(context, v) } catch (e: IllegalArgumentException) { return e.message ?: "Bad value." }
        val after = s.read(context)
        if (before == after) return "${s.label} was already $after. Nothing changed."
        synchronized(made) { if (made.none { it.first == s.key }) made += s.key to before }
        return "Changed: ${s.label} $before → $after. An Undo button is attached to your reply. Tell the user in one short sentence." +
            (note?.let { "\nNOTE: $it" } ?: "")
    }

    /** "key=old;key=old" for the reply's Undo button, or null; forgets them. */
    fun take(): String? = synchronized(made) {
        made.takeIf { it.isNotEmpty() }?.joinToString(";") { "${it.first}=${it.second}" }.also { made.clear() }
    }

    /** Puts back the values recorded in an Undo string; returns what was restored. */
    suspend fun undo(context: Context, encoded: String): String =
        encoded.split(';').mapNotNull { part ->
            val (k, v) = part.split('=', limit = 2).takeIf { it.size == 2 } ?: return@mapNotNull null
            val s = find(k) ?: return@mapNotNull null
            runCatching { s.write(context, v) }.getOrNull()
            "${s.label}: $v"
        }.joinToString(", ").ifBlank { "Nothing to undo." }

    /** Friendly labels for an Undo string, e.g. "Speak replies out loud". */
    fun labels(encoded: String): String =
        encoded.split(';').mapNotNull { find(it.substringBefore('='))?.label }.joinToString(", ")
}
