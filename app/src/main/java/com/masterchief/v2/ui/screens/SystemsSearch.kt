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
    PROVIDERS("AI Providers"), CONNECTIONS("Connections"), LOCAL("On this phone"), CORE("AI Core"), MEMORY("Memory"), PHONE("Phone Access"), DOCS("Documents & Photos"), CLEAN("Smart Clean"),
    AUTO("Automations"), RESTART("After a restart"), FINANCE("Finance"), EXTRAS("Extras"), UPDATES("Updates & Skills"), EMAIL("Email"),
    SECURITY("Identity & Security"), VOICE("Voice"), PORTRAITS("Portrait Studio"), BACKDROPS("Backdrops"), INTERFACE("Floating icons & start-up"), ABOUT("About"),
    SOUND("Sound effects & music"), BACKGROUND("Run in background"), NOTIFY("Notifications");

    val group: SysGroup get() = SysGroup.entries.first { this in it.panels }

    /** "Systems → Voice & sound → Voice" */
    val path: String get() = if (group.panels.size == 1) "Systems → ${group.title}" else "Systems → ${group.title} → $title"
}

/**
 * The Systems screen's pages. The main page shows quick switches and one row per group; each row opens a
 * page holding only that group's panels. [more] groups are listed apart, below the settings.
 */
enum class SysGroup(val title: String, val subtitle: String, val panels: List<SysPanel>, val more: Boolean = false) {
    AI("AI & memory", "Providers and keys, model per role, connections, memory",
        listOf(SysPanel.CORE, SysPanel.PROVIDERS, SysPanel.CONNECTIONS, SysPanel.LOCAL, SysPanel.MEMORY)),
    VOICE("Voice & sound", "Voices, wake word, listening, sound effects, boot music",
        listOf(SysPanel.VOICE, SysPanel.SOUND)),
    AUTO("Automations", "Briefing, routines, reminders, nudges, notifications, email alerts, clean-up",
        listOf(SysPanel.AUTO, SysPanel.NOTIFY, SysPanel.EMAIL, SysPanel.DOCS, SysPanel.CLEAN)),
    SECURITY("Security & privacy", "App lock, fingerprint, voice signature",
        listOf(SysPanel.SECURITY)),
    LOOK("Look & feel", "Floating icons, boot sequence, backdrops, portraits",
        listOf(SysPanel.INTERFACE, SysPanel.BACKDROPS, SysPanel.PORTRAITS)),
    ACCESS("Permissions & startup", "What Spartan may use, running in the background, after a restart",
        listOf(SysPanel.PHONE, SysPanel.BACKGROUND, SysPanel.RESTART)),
    FINANCE("Finance", "Markets, wallet, spending, budgets", listOf(SysPanel.FINANCE), more = true),
    EXTRAS("Extras", "Scam shield, caller announce, recorder, lost phone, wellbeing, assistant", listOf(SysPanel.EXTRAS), more = true),
    UPDATES("Updates & developer", "Updates, skills, crash reports, self-build", listOf(SysPanel.UPDATES), more = true),
    ABOUT("About", "Version and device", listOf(SysPanel.ABOUT), more = true),
}

/** One findable setting: what it's called, where it lives, and other words people might search for. */
data class SysEntry(val label: String, val panel: SysPanel, val words: String = "")

object SystemsIndex {
    val entries: List<SysEntry> = listOf(
        // AI
        SysEntry("OpenRouter API key", SysPanel.PROVIDERS, "key token provider models free"),
        SysEntry("Gemini API key", SysPanel.PROVIDERS, "google ai studio key natural voices transcription"),
        SysEntry("Local AI server (Ollama / LM Studio)", SysPanel.PROVIDERS, "offline computer wifi address"),
        SysEntry("After a restart — start by itself, wake word, screen control", SysPanel.RESTART, "reboot restart boot auto start autostart auto launch power on turn on startup screen control accessibility switched off wake word not listening"),
        SysEntry("Backdrops — a picture behind each screen", SysPanel.BACKDROPS, "background wallpaper backdrop image picture theme look generate gallery darken"),
        SysEntry("Web search & online answers (on/off)", SysPanel.CONNECTIONS, "internet online web search google browse chatgpt research news"),
        SysEntry("Internet check — is it my connection or Spartan?", SysPanel.CONNECTIONS, "internet speed test network signal slow weak bad connection offline lag delay wifi 5g 4g data broken"),
        SysEntry("Spartan's own AI — understands you without internet", SysPanel.LOCAL, "local ai offline model brain download on this phone private try it"),
        SysEntry("Offline conversation — talk without the internet", SysPanel.LOCAL, "local ai chat liquid lfm offline model download private no internet full"),
        SysEntry("Offline commands — what works without internet", SysPanel.LOCAL, "offline local ai no internet instant commands reflex learned learning phrases remember forget private on device"),
        SysEntry("Connections — switch each API on or off", SysPanel.CONNECTIONS, "api apis switch toggle disable enable off on openrouter gemini email prices news weather solana github network privacy block"),
        SysEntry("Model for Cortana / Chief / Quick / Backup", SysPanel.CORE, "ai model brain choose change role llm slow wrong answers dumb errors failing rate limit free smarter faster"),
        // Memory
        SysEntry("Learn from conversations", SysPanel.MEMORY, "remember memory facts"),
        SysEntry("Share chats & web searches between Cortana & Chief", SysPanel.MEMORY, "context web page results share each other conversation separate privacy"),
        SysEntry("Erase memories", SysPanel.MEMORY, "forget delete wipe"),
        SysEntry("Erase chat history", SysPanel.MEMORY, "clear conversations delete"),
        // Phone access
        SysEntry("Phone permissions (notifications, SMS, calendar, contacts, call log, files, usage, screen)", SysPanel.PHONE,
            "access grant permission notification text messages calendar contacts calls files photos location usage screen control accessibility dnd battery background"),
        SysEntry("Screen control (Master Chief operates apps)", SysPanel.PHONE, "accessibility tap type operate"),
        SysEntry("Sending messages — you hear each one and approve it", SysPanel.PHONE, "send message whatsapp sensitive approve sent without asking confirm before"),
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
        SysEntry("Memory card", SysPanel.DOCS, "sd card microsd look after storage by itself automatic sort folders undo test fake move videos photos backup back up eject format space"),
        SysEntry("Photo search", SysPanel.DOCS, "pictures gallery places"),
        // Automations
        SysEntry("Morning briefing", SysPanel.AUTO, "daily brief weather news wake read aloud email it"),
        SysEntry("Wake-up time & bedtime", SysPanel.AUTO, "alarm sleep routine morning night"),
        SysEntry("City for weather", SysPanel.AUTO, "location forecast"),
        SysEntry("Proactive nudges (Cortana speaks up)", SysPanel.AUTO, "suggestions hints proactive too many interruptions annoying nags pops up keeps talking disturbing"),
        SysEntry("Cortana, on her own — brings things up like a friend", SysPanel.AUTO, "proactive human touch thoughtful interesting asks how it went email location topics stop leave alone think now"),
        SysEntry("Parking — rules, time left, where's my car", SysPanel.AUTO, "park car paid free limit nudge car bus ride bluetooth ticket fine location where did i park"),
        SysEntry("What each buzz means", SysPanel.AUTO, "vibration vibrate pattern buzzes message whatsapp bank money missed call parking urgent vip"),
        SysEntry("Stay quiet on silent", SysPanel.AUTO, "silent mute volume do not disturb vibrate buzz speak out loud"),
        SysEntry("Only vibrate in my pocket", SysPanel.AUTO, "pocket bag quiet speak out loud private vibrate earbuds discreet"),
        SysEntry("Keeping an eye on — follow-ups she noted by herself", SysPanel.AUTO, "follow up follow-up unfinished business introspection look back proactive remembers reflect"),
        SysEntry("Notification manager — clears old & unimportant ones by itself", SysPanel.NOTIFY, "notification notifications clear clean tidy piled up pile too many excessive shade digest mute noisy buzzing spam junk"),
        SysEntry("Notification VIPs — always let through", SysPanel.NOTIFY, "vip important people contacts always allow priority never clear favourite starred"),
        SysEntry("Notification limits — how many & how old", SysPanel.NOTIFY, "limit count age hours maximum per app keep longer clears too soon too fast"),
        SysEntry("Never-clear apps", SysPanel.NOTIFY, "never clear keep protect exclude app notifications disappeared missing vanished"),
        SysEntry("Noisy apps — never opened", SysPanel.NOTIFY, "noisy apps turn off notifications spam junk report bundle bundled"),
        SysEntry("Suggest reminders from messages", SysPanel.NOTIFY, "reminder suggestion message time meeting"),
        SysEntry("Reminders", SysPanel.AUTO, "remind alarms urgent vibrate"),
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
        SysEntry("Listen only to my voice (after waking)", SysPanel.SECURITY, "voice check conversation talking other people tv television video responds answering strangers ignore others speaker recognition"),
        SysEntry("Voice signature (answer only my voice)", SysPanel.SECURITY, "voiceprint voice match lock enroll tv television someone else other people strangers wakes waking up random answers others earbuds bluetooth headset ignores me"),
        // Voice
        SysEntry("Microphone (phone / Bluetooth earbuds)", SysPanel.VOICE, "mic microphone bluetooth earbuds headset earphones airpods listening through input"),
        SysEntry("Voice engine (natural / phone voice)", SysPanel.VOICE, "voice tts speak natural gemini robotic sounds weird strange slow delay offline"),
        SysEntry("Cortana & Chief voices", SysPanel.VOICE, "voice pitch speed rate choose"),
        SysEntry("Character effects", SysPanel.VOICE, "effect robot filter subtle full"),
        SysEntry("Wake word", SysPanel.VOICE, "hey cortana hands free listen not listening doesn't hear deaf ignores me wakes by itself false trigger mic microphone"),
        SysEntry("New wake listener (trial)", SysPanel.VOICE, "wake word listener tiny battery drain false wakes trial new old switch back"),
        SysEntry("Speak replies", SysPanel.VOICE, "read aloud talk too talkative quiet silent stop talking won't talk no sound mute voice"),
        SysEntry("Keep listening after a reply", SysPanel.VOICE, "conversation continuous follow up keeps listening stops listening after answer"),
        SysEntry("Talk over to interrupt", SysPanel.VOICE, "barge in interrupt cuts herself off stops mid sentence can't stop her"),
        // Look & feel
        SysEntry("Portraits (Cortana & Chief pictures)", SysPanel.PORTRAITS, "portrait avatar picture image generate gallery"),
        SysEntry("Floating icons", SysPanel.INTERFACE, "bubble overlay over apps icon in the way covering blocking hide missing disappeared gone"),
        SysEntry("Sound effects", SysPanel.SOUND, "sounds tones sfx beeping noises annoying quiet"),
        SysEntry("Boot music & theme tones", SysPanel.SOUND, "boot startup music song intro tones"),
        SysEntry("Boot sequence (animated start-up)", SysPanel.INTERFACE, "boot startup animation intro slow skip"),
        SysEntry("Allow background (battery)", SysPanel.BACKGROUND, "battery optimisation background killed stops working closes by itself disappears dies sleeping coloros"),
        SysEntry("About / version", SysPanel.ABOUT, "version build"),
    )

    /**
     * Best matches first. Every word typed must appear somewhere (label, panel or keywords); prefix matches count.
     * When a whole sentence matches nothing that way ("Cortana keeps waking up when the TV is on"), falls back to
     * the settings that share the most meaningful words with it.
     */
    fun search(q: String): List<SysEntry> {
        val words = q.lowercase().split(Regex("\\s+")).map { it.trim(',', '.', '?', '!', '"', '\'') }.filter { it.isNotBlank() }
        if (words.isEmpty()) return emptyList()
        return strict(words).ifEmpty { if (words.size >= 3) loose(words) else emptyList() }
    }

    private val stop = setOf(
        "the", "a", "an", "and", "or", "but", "is", "are", "was", "it", "its", "to", "of", "in", "on", "at", "for", "with",
        "my", "me", "i", "im", "i'm", "she", "her", "he", "him", "you", "your", "when", "what", "why", "how", "can", "cant",
        "can't", "do", "does", "dont", "don't", "doesnt", "not", "no", "too", "very", "keeps", "keep", "always", "every",
        "time", "this", "that", "there", "be", "been", "get", "gets", "got", "make", "makes", "want", "need", "should",
        "would", "could", "just", "still", "even", "so", "if", "from", "by", "up", "out", "off", "all", "any", "some",
        "cortana", "chief", "spartan", "app", "phone", "setting", "settings", "change", "where", "find", "turn",
    )

    private fun strict(words: List<String>): List<SysEntry> =
        entries.mapNotNull { e ->
            val label = e.label.lowercase()
            val hay = label + " " + e.panel.title.lowercase() + " " + e.words
            val tokens = hay.split(Regex("[^a-z0-9]+"))
            if (!words.all { w -> hay.contains(w) || tokens.any { it.startsWith(w) || (w.length > 4 && w.startsWith(it) && it.length > 3) } }) return@mapNotNull null
            val score = words.sumOf { w -> (if (label.contains(w)) 3 else 0) + (if (label.startsWith(w)) 2 else 0) + (if (e.panel.title.lowercase().contains(w)) 1 else 0) }
            e to score
        }.sortedByDescending { it.second }.map { it.first }

    private fun loose(words: List<String>): List<SysEntry> {
        val keys = words.filter { it !in stop && it.length >= 2 }
        if (keys.isEmpty()) return emptyList()
        return entries.mapNotNull { e ->
            val label = e.label.lowercase()
            val tokens = (label + " " + e.panel.title.lowercase() + " " + e.words).split(Regex("[^a-z0-9']+")).filter { it.isNotBlank() }
            val hits = keys.count { w -> tokens.any { t -> t == w || (w.length >= 4 && t.length >= 4 && (t.startsWith(w) || w.startsWith(t))) } }
            if (hits == 0) null else e to hits * 3 + keys.count { label.contains(it) }
        }.sortedByDescending { it.second }.take(5).map { it.first }
    }

    /** Every setting, grouped by panel — what Cortana reads to work out which setting fixes a problem. */
    fun guide(): String = entries.groupBy { it.panel }.entries.joinToString("\n") { (panel, list) ->
        "${panel.name} (${panel.path}): " + list.joinToString("; ") { it.label }
    }

    /** A panel by its id (VOICE) or title (Voice, "Phone Access"). */
    fun panel(name: String?): SysPanel? {
        val n = name?.trim()?.removePrefix("Systems")?.trim(' ', '→', '>', '-')?.trim() ?: return null
        return SysPanel.entries.firstOrNull { it.name.equals(n, true) || it.title.equals(n, true) }
            ?: SysPanel.entries.firstOrNull { it.title.contains(n, true) || n.contains(it.title, true) }
    }
}

/**
 * Taking the user to a setting. Cortana's open_setting tool [offer]s a panel; her reply then carries an
 * "Open Systems → …" button. Tapping it (or the search jumping) calls [open]; the app switches to Systems,
 * which scrolls to the panel, outlines it and calls [done].
 */
object SettingsJump {
    private var offered: SysPanel? = null

    @Synchronized fun offer(p: SysPanel) { offered = p }

    /** The panel offered during this reply, if any (and forgets it). */
    @Synchronized fun take(): SysPanel? = offered.also { offered = null }

    val request = kotlinx.coroutines.flow.MutableStateFlow<SysPanel?>(null)

    /** What Systems is showing: a group's name, or [com.masterchief.v2.local.Pages.MAIN] / PICKER. */
    @Volatile var showing = ""

    /** The Skills list is part-way down its panel: scroll to it rather than to the panel's top. */
    @Volatile var toSkills = false
    /** Where the Skills heading is on the screen now. */
    @Volatile var skillsY = 0f

    fun open(p: SysPanel, skills: Boolean = false) { toSkills = skills; request.value = p }

    fun done() { request.value = null }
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
                    Text(e.panel.path, style = MaterialTheme.typography.bodySmall, color = Spartan.Holo)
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
