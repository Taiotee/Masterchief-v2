package com.masterchief.v2.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.masterchief.v2.ui.theme.Spartan

/** Sections of the Systems screen that search can jump to. */
enum class SysPanel(val title: String) {
    PROVIDERS("AI Providers"), CONNECTIONS("Connections"), CORE("AI Core"), MEMORY("Memory"), PHONE("Phone Access"), DOCS("Documents & Photos"), CLEAN("Smart Clean"),
    AUTO("Automations"), DISCRETION("Discretion"), RESTART("After a restart"), FINANCE("Finance"), EXTRAS("Extras"), UPDATES("Updates & Skills"), EMAIL("Email"),
    SECURITY("Identity & Security"), VOICE("Voice"), PORTRAITS("Portrait Studio"), BACKDROPS("Backdrops"), INTERFACE("Interface"), ABOUT("About"),
}

/** One findable setting: what it's called, where it lives, and other words people might search for. */
data class SysEntry(val label: String, val panel: SysPanel, val words: String = "")

object SystemsIndex {
    val entries: List<SysEntry> = listOf(
        // AI
        SysEntry("OpenRouter API key", SysPanel.PROVIDERS, "key token provider models free"),
        SysEntry("Gemini API key", SysPanel.PROVIDERS, "google ai studio key natural voices transcription"),
        SysEntry("Local AI server (Ollama / LM Studio)", SysPanel.PROVIDERS, "offline computer wifi address"),
        SysEntry("Discretion — when to speak, vibrate or stay quiet", SysPanel.DISCRETION, "pocket vibrate vibration haptic quiet silent intrusive interrupt importance urgent earbuds meeting night do not disturb dnd alerts notifications speak catch up"),
        SysEntry("After a restart — start by itself, wake word, screen control", SysPanel.RESTART, "reboot restart boot auto start autostart auto launch power on turn on startup screen control accessibility switched off wake word not listening"),
        SysEntry("Backdrops — a picture behind each screen", SysPanel.BACKDROPS, "background wallpaper backdrop image picture theme look generate gallery darken"),
        SysEntry("Web search & online answers (on/off)", SysPanel.CONNECTIONS, "internet online web search google browse chatgpt research news"),
        SysEntry("Connections — switch each API on or off", SysPanel.CONNECTIONS, "api apis switch toggle disable enable off on openrouter gemini email prices news weather solana github network privacy block"),
        SysEntry("Model for Cortana / Chief / Quick / Backup", SysPanel.CORE, "ai model brain choose change role llm"),
        // Memory
        SysEntry("Learn from conversations", SysPanel.MEMORY, "remember memory facts"),
        SysEntry("Erase memories", SysPanel.MEMORY, "forget delete wipe"),
        SysEntry("Erase chat history", SysPanel.MEMORY, "clear conversations delete"),
        // Phone access
        SysEntry("Phone permissions (notifications, SMS, calendar, contacts, call log, files, usage, screen)", SysPanel.PHONE,
            "access grant permission notification text messages calendar contacts calls files photos location usage screen control accessibility dnd battery background"),
        SysEntry("Screen control (Master Chief operates apps)", SysPanel.PHONE, "accessibility tap type operate"),
        SysEntry("Sending in apps — ask before sending", SysPanel.PHONE, "send message whatsapp sensitive approve"),
        SysEntry("Test sending in Muse", SysPanel.PHONE, "send test"),
        SysEntry("Last sends", SysPanel.PHONE, "history sent messages"),
        // Documents
        SysEntry("Smart clean (removes useless files by itself)", SysPanel.CLEAN, "junk clean cleaner useless blurry burst screenshots otp greetings gif thumbnails apk empty folders storage space"),
        SysEntry("Spartan Bin — restore cleaned files", SysPanel.CLEAN, "recycle trash undo restore recover deleted bin"),
        SysEntry("Protected folders", SysPanel.CLEAN, "never touch keep safe exclude"),
        SysEntry("Remove duplicate files", SysPanel.DOCS, "duplicates clean up storage delete copies"),
        SysEntry("Auto-remove duplicates", SysPanel.DOCS, "automatic cleanup"),
        SysEntry("Read text in pictures", SysPanel.DOCS, "ocr photos text images"),
        SysEntry("Storage", SysPanel.DOCS, "space free disk full"),
        SysEntry("Photo search", SysPanel.DOCS, "pictures gallery places"),
        // Automations
        SysEntry("Morning briefing", SysPanel.AUTO, "daily brief weather news wake read aloud email it"),
        SysEntry("Wake-up time & bedtime", SysPanel.AUTO, "alarm sleep routine morning night"),
        SysEntry("City for weather", SysPanel.AUTO, "location forecast"),
        SysEntry("Proactive nudges (Cortana speaks up)", SysPanel.AUTO, "suggestions hints proactive"),
        SysEntry("Notifications — tidy & speak urgent ones", SysPanel.AUTO, "mute digest clean notification urgent"),
        SysEntry("Reminders", SysPanel.AUTO, "remind alarms"),
        SysEntry("Routines", SysPanel.AUTO, "drive driving wake normal mode"),
        // Finance
        SysEntry("Spending this month", SysPanel.FINANCE, "money bank budget transactions ledger"),
        SysEntry("Scan bank alerts", SysPanel.FINANCE, "sms bank import transactions"),
        SysEntry("Budgets & unusual-spend alerts", SysPanel.FINANCE, "budget overspend alert"),
        SysEntry("Sunday money review", SysPanel.FINANCE, "weekly review"),
        SysEntry("Markets & charts", SysPanel.FINANCE, "crypto price bitcoin solana sol chart coin watchlist"),
        SysEntry("Price alerts", SysPanel.FINANCE, "crypto alert above below"),
        SysEntry("News early warnings", SysPanel.FINANCE, "crypto news"),
        SysEntry("Solana wallet (watch-only)", SysPanel.FINANCE, "wallet address phantom balance tokens"),
        // Extras
        SysEntry("Scam shield", SysPanel.EXTRAS, "scam fraud phishing warning fake"),
        SysEntry("Caller announce", SysPanel.EXTRAS, "call ringing who is calling announce"),
        SysEntry("Recorder (meetings, lectures)", SysPanel.EXTRAS, "record transcribe audio memo"),
        SysEntry("Lost-phone mode", SysPanel.EXTRAS, "lost stolen find ring locate sim secret word"),
        SysEntry("Power off, restart & scheduled power on/off", SysPanel.EXTRAS, "power shutdown turn off restart reboot schedule switch on"),
        SysEntry("Wellbeing — screen time, steps, battery, data", SysPanel.EXTRAS, "screen time steps health battery temperature data usage"),
        SysEntry("Weekly debrief", SysPanel.EXTRAS, "sunday report"),
        SysEntry("AI health (rampancy monitor)", SysPanel.EXTRAS, "ai usage errors tokens cost"),
        SysEntry("Default assistant & widget", SysPanel.EXTRAS, "assistant long press home power widget home screen"),
        SysEntry("Service medals", SysPanel.EXTRAS, "medals achievements awards"),
        // Updates
        SysEntry("Check for updates / install", SysPanel.UPDATES, "update upgrade new version install apk"),
        SysEntry("Brain updates", SysPanel.UPDATES, "scam patterns brain"),
        SysEntry("Crash report", SysPanel.UPDATES, "crash bug fix"),
        SysEntry("Skills", SysPanel.UPDATES, "skill teach routine approve"),
        SysEntry("Self-build (Cortana changes her own code)", SysPanel.UPDATES, "self build feature change code github"),
        SysEntry("GitHub token", SysPanel.UPDATES, "github token private repo"),
        // Email
        SysEntry("Email accounts", SysPanel.EMAIL, "gmail mail outlook imap add account"),
        SysEntry("Important email alerts", SysPanel.EMAIL, "email notification"),
        // Security
        SysEntry("Lock Spartan OS (app lock)", SysPanel.SECURITY, "lock pin fingerprint biometric"),
        SysEntry("Fingerprint to send", SysPanel.SECURITY, "biometric approve send"),
        SysEntry("Voice signature (answer only my voice)", SysPanel.SECURITY, "voiceprint voice match lock enroll"),
        // Voice
        SysEntry("Voice engine (natural / phone voice)", SysPanel.VOICE, "voice tts speak natural gemini robotic"),
        SysEntry("Cortana & Chief voices", SysPanel.VOICE, "voice pitch speed rate choose"),
        SysEntry("Character effects", SysPanel.VOICE, "effect robot filter subtle full"),
        SysEntry("Wake word", SysPanel.VOICE, "hey cortana hands free listen"),
        SysEntry("Speak replies", SysPanel.VOICE, "read aloud talk"),
        SysEntry("Keep listening after a reply", SysPanel.VOICE, "conversation continuous follow up"),
        SysEntry("Talk over to interrupt", SysPanel.VOICE, "barge in interrupt"),
        // Look & feel
        SysEntry("Portraits (Cortana & Chief pictures)", SysPanel.PORTRAITS, "portrait avatar picture image generate gallery"),
        SysEntry("Floating icons", SysPanel.INTERFACE, "bubble overlay over apps"),
        SysEntry("Sound effects", SysPanel.INTERFACE, "sounds tones sfx"),
        SysEntry("Boot music & boot sequence", SysPanel.INTERFACE, "boot startup music song intro"),
        SysEntry("Allow background (battery)", SysPanel.INTERFACE, "battery optimisation background killed"),
        SysEntry("About / version", SysPanel.ABOUT, "version build"),
    )

    /** Best matches first. Every word typed must appear somewhere (label, panel or keywords); prefix matches count. */
    fun search(q: String): List<SysEntry> {
        val words = q.lowercase().split(Regex("\\s+")).map { it.trim(',', '.', '?') }.filter { it.isNotBlank() }
        if (words.isEmpty()) return emptyList()
        return entries.mapNotNull { e ->
            val label = e.label.lowercase()
            val hay = label + " " + e.panel.title.lowercase() + " " + e.words
            val tokens = hay.split(Regex("[^a-z0-9]+"))
            if (!words.all { w -> hay.contains(w) || tokens.any { it.startsWith(w) || (w.length > 4 && w.startsWith(it) && it.length > 3) } }) return@mapNotNull null
            val score = words.sumOf { w -> (if (label.contains(w)) 3 else 0) + (if (label.startsWith(w)) 2 else 0) + (if (e.panel.title.lowercase().contains(w)) 1 else 0) }
            e to score
        }.sortedByDescending { it.second }.map { it.first }
    }
}

@Composable
fun SystemsSearchBar(query: String, onQuery: (String) -> Unit, focus: FocusRequester, onSubmit: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().border(1.dp, Spartan.Holo.copy(alpha = 0.5f)).background(Spartan.Panel).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("⌕", style = MaterialTheme.typography.titleMedium, color = Spartan.Holo)
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f)) {
            BasicTextField(
                value = query, onValueChange = onQuery, singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = Spartan.Text),
                cursorBrush = SolidColor(Spartan.Holo),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
                decorationBox = { inner ->
                    if (query.isEmpty()) Text("Search settings — or anything", style = MaterialTheme.typography.bodyMedium, color = Spartan.TextDim)
                    inner()
                },
            )
        }
        if (query.isNotEmpty()) Text("✕", style = MaterialTheme.typography.titleMedium, color = Spartan.TextDim,
            modifier = Modifier.clickable { onQuery("") }.padding(start = 10.dp))
    }
}

@Composable
fun SystemsSearchResults(query: String, results: List<SysEntry>, onPick: (SysEntry) -> Unit, onAsk: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().border(1.dp, Spartan.Holo.copy(alpha = 0.35f)).background(Spartan.Void.copy(alpha = 0.97f))) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
            items(results.take(12)) { e ->
                Column(Modifier.fillMaxWidth().clickable { onPick(e) }.padding(horizontal = 14.dp, vertical = 10.dp)) {
                    Text(e.label, style = MaterialTheme.typography.bodyMedium, color = Spartan.Text)
                    Text("Systems → ${e.panel.title}", style = MaterialTheme.typography.bodySmall, color = Spartan.Holo)
                }
            }
            item {
                Column(Modifier.fillMaxWidth().clickable { onAsk(query) }.background(Spartan.HoloViolet.copy(alpha = 0.10f)).padding(horizontal = 14.dp, vertical = 12.dp)) {
                    Text("◈ Ask Cortana to find “$query”", style = MaterialTheme.typography.bodyMedium, color = Spartan.HoloViolet)
                    Text(if (results.isEmpty()) "No setting matches — she can search your files, messages, emails, money, photos and memories."
                        else "Search your files, messages, emails, money, photos and memories too.",
                        style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
                }
            }
        }
    }
}
