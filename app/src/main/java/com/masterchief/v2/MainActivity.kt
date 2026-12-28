package com.masterchief.v2

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.masterchief.v2.overlay.FloatingBubbleService
import com.masterchief.v2.sound.Sfx
import com.masterchief.v2.ui.ChatViewModel
import com.masterchief.v2.conversation.Persona
import com.masterchief.v2.ui.screens.VoicePanel
import com.masterchief.v2.voice.WakeWord
import com.masterchief.v2.ui.SettingsViewModel
import com.masterchief.v2.ui.components.HudBackground
import com.masterchief.v2.ui.screens.BootScreen
import com.masterchief.v2.ui.screens.ChatScreen
import com.masterchief.v2.ui.screens.CommandScreen
import com.masterchief.v2.ui.screens.SystemsScreen
import com.masterchief.v2.ui.theme.Spartan
import com.masterchief.v2.ui.theme.SpartanTheme

enum class Tab(val label: String) { COMMAND("Command"), CORTANA("Cortana"), CHIEF("Chief"), WEB("Web"), SYSTEMS("Systems") }

class MainActivity : androidx.fragment.app.FragmentActivity() {

    private val chat: ChatViewModel by viewModels()
    private val systems: SettingsViewModel by viewModels()

    private val tab = mutableStateOf(Tab.COMMAND)

    // App lock (fingerprint to enter)
    private val locked = mutableStateOf(false)
    private val lockMessage = mutableStateOf<String?>(null)
    private var leftAt = 0L

    private fun verify() {
        com.masterchief.v2.security.Biometrics.authenticate(
            this, "Spartan OS", "Verify your identity",
            onOk = { locked.value = false; asksWho = false; lockMessage.value = null },
            onFail = { lockMessage.value = it },
        )
    }

    override fun onPause() {
        super.onPause()
        inFront = false
    }

    override fun onStop() {
        super.onStop()
        leftAt = android.os.SystemClock.elapsedRealtime()
    }

    override fun onStart() {
        super.onStart()
        if (leftAt > 0 && android.os.SystemClock.elapsedRealtime() - leftAt > 60_000 &&
            systems.settings.value.security.appLock && !locked.value
        ) locked.value = true
    }
    private var booted = mutableStateOf(false)

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val micGrantedState = mutableStateOf(false)
    private var afterMic: (() -> Unit)? = null
    private val micPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            micGrantedState.value = granted
            if (granted) afterMic?.invoke() else Toast.makeText(this, "Microphone permission is needed for voice", Toast.LENGTH_LONG).show()
            afterMic = null
        }

    private fun hasMic() = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Runs [action] once the microphone permission is granted (asking if needed). */
    private fun withMic(action: () -> Unit) {
        if (hasMic()) action() else { afterMic = action; micPermission.launch(Manifest.permission.RECORD_AUDIO) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState != null) booted.value = true
        else locked.value = kotlinx.coroutines.runBlocking { SpartanApp.instance.settings.current().security.appLock }
        micGrantedState.value = hasMic()
        WakeWord.refresh(this)
        systems.loadVoices()
        // brought back after Android closed it: that request was already dealt with
        if (savedInstanceState == null) handleOpen(intent)

        setContent {
            SpartanTheme {
                val settings by systems.settings.collectAsState()
                val models by systems.models.collectAsState()
                val toast by systems.toast.collectAsState()
                val portraitStatus by systems.portraitStatus.collectAsState()
                // A settings button in a chat reply: switch to Systems (the screen itself scrolls to the panel).
                val settingsJump by com.masterchief.v2.ui.screens.SettingsJump.request.collectAsState()
                androidx.compose.runtime.LaunchedEffect(settingsJump) {
                    if (settingsJump != null) { booted.value = true; go(Tab.SYSTEMS) }
                }
                val cropping by systems.cropping.collectAsState()
                val voices by systems.voices.collectAsState()
                val wakeModel by systems.wakeModel.collectAsState()
                val listening by chat.listening.collectAsState()
                val partial by chat.partial.collectAsState()
                val notice by chat.notice.collectAsState()
                val draft by chat.draft.collectAsState()
                val micGranted by micGrantedState
                val cortanaUi by chat.cortana.collectAsState()
                val chiefUi by chat.chief.collectAsState()

                // Re-check permissions every time we come back to the app.
                var overlayGranted by remember { mutableStateOf(Settings.canDrawOverlays(this)) }
                var batteryExempt by remember { mutableStateOf(isBatteryExempt()) }
                val owner = LocalLifecycleOwner.current
                DisposableEffect(owner) {
                    val observer = LifecycleEventObserver { _, e ->
                        if (e == Lifecycle.Event.ON_RESUME) {
                            micGrantedState.value = hasMic()
                            overlayGranted = Settings.canDrawOverlays(this@MainActivity)
                            batteryExempt = isBatteryExempt()
                        }
                    }
                    owner.lifecycle.addObserver(observer)
                    onDispose { owner.lifecycle.removeObserver(observer) }
                }
                // The presence service hosts the floating icons and the wake word.
                LaunchedEffect(settings.overlayOn, overlayGranted, settings.voice.wakeWord, micGranted, wakeModel) {
                    val wantIcons = settings.overlayOn && overlayGranted
                    val wantWake = settings.voice.wakeWord && micGranted && wakeModel == WakeWord.ModelState.Ready
                    if (wantIcons || wantWake) FloatingBubbleService.start(this@MainActivity)
                    else FloatingBubbleService.stop(this@MainActivity)
                }
                LaunchedEffect(notice) {
                    notice?.let { Toast.makeText(this@MainActivity, it, Toast.LENGTH_SHORT).show(); chat.noticeShown() }
                }
                LaunchedEffect(toast) {
                    toast?.let { Toast.makeText(this@MainActivity, it, Toast.LENGTH_SHORT).show(); systems.toastShown() }
                }

                val showBoot = !booted.value && settings.bootAnimationOn
                if (locked.value) {
                    com.masterchief.v2.ui.screens.LockScreen(lockMessage.value) { verify() }
                } else if (showBoot) {
                    BootScreen { booted.value = true }
                } else {
                    HudBackground {
                        val bdScreen = when (tab.value) {
                            Tab.COMMAND -> com.masterchief.v2.data.BackdropStore.Screen.COMMAND
                            Tab.CORTANA -> com.masterchief.v2.data.BackdropStore.Screen.CORTANA
                            Tab.CHIEF -> com.masterchief.v2.data.BackdropStore.Screen.CHIEF
                            Tab.WEB -> com.masterchief.v2.data.BackdropStore.Screen.WEB
                            Tab.SYSTEMS -> com.masterchief.v2.data.BackdropStore.Screen.SYSTEMS
                        }
                        com.masterchief.v2.ui.components.Backdrop(bdScreen)
                        val bdVersion by com.masterchief.v2.data.BackdropStore.version.collectAsState()
                        val hasPic = remember(bdScreen, bdVersion) {
                            com.masterchief.v2.data.BackdropStore.on(this@MainActivity) &&
                                com.masterchief.v2.data.BackdropStore.load(this@MainActivity, bdScreen) != null
                        }
                        androidx.compose.runtime.CompositionLocalProvider(com.masterchief.v2.ui.components.LocalSeeThrough provides hasPic) {
                        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
                            Box(Modifier.weight(1f)) {
                                AnimatedContent(
                                    targetState = tab.value,
                                    transitionSpec = {
                                        (fadeIn(tween(260)) + slideInVertically(tween(260)) { it / 24 }) togetherWith fadeOut(tween(160))
                                    },
                                    label = "tabs"
                                ) { t ->
                                    when (t) {
                                        Tab.COMMAND -> CommandScreen(
                                            settings = settings,
                                            holo = cortanaUi.holo,
                                            overlayGranted = overlayGranted,
                                            onTalk = { go(Tab.CORTANA) },
                                            onChief = { go(Tab.CHIEF) },
                                            onSystems = { go(Tab.SYSTEMS) },
                                            onWeb = { go(Tab.WEB) },
                                        )
                                        Tab.WEB -> com.masterchief.v2.ui.screens.WebScreen()
                                        Tab.CORTANA -> ChatScreen(
                                            Persona.CORTANA, cortanaUi, { chat.send(Persona.CORTANA, it, byUser = true) }, { chat.clear(Persona.CORTANA) },
                                            listening = listening == Persona.CORTANA, partial = partial,
                                            onMic = { withMic { chat.listen(Persona.CORTANA) } },
                                            draft = draft?.takeIf { it.first == Persona.CORTANA }?.second, onDraftTaken = chat::draftTaken,
                                        )
                                        Tab.CHIEF -> ChatScreen(
                                            Persona.CHIEF, chiefUi, { chat.send(Persona.CHIEF, it, byUser = true) }, { chat.clear(Persona.CHIEF) },
                                            listening = listening == Persona.CHIEF, partial = partial,
                                            onMic = { withMic { chat.listen(Persona.CHIEF) } },
                                            draft = draft?.takeIf { it.first == Persona.CHIEF }?.second, onDraftTaken = chat::draftTaken,
                                        )
                                        Tab.SYSTEMS -> SystemsScreen(
                                            settings = settings,
                                            models = models,
                                            overlayGranted = overlayGranted,
                                            batteryExempt = batteryExempt,
                                            onSaveKey = systems::saveKey,
                                            onFetch = systems::fetchModels,
                                            onChoose = { r, c -> systems.choose(r, c) },
                                            onSounds = { systems.setSounds(it) },
                                            onBoot = { systems.setBoot(it) },
                                            onOverlay = { on -> toggleOverlay(on, overlayGranted) },
                                            onBatteryExempt = ::requestBatteryExemption,
                                            portraitStatus = portraitStatus,
                                            onGeneratePortrait = systems::generatePortrait,
                                            onGalleryPortrait = systems::startCrop,
                                            onResetPortrait = systems::resetPortrait,
                                            cropping = cropping,
                                            onCropSave = systems::saveCrop,
                                            onCropCancel = systems::cancelCrop,
                                            onAskCortana = { q -> tab.value = Tab.CORTANA; chat.send(Persona.CORTANA, q) },
                                            voicePanel = {
                                                VoicePanel(
                                                    voice = settings.voice,
                                                    voices = voices,
                                                    wakeModel = wakeModel,
                                                    micGranted = micGranted,
                                                    onChange = systems::updateVoice,
                                                    onTest = { systems.testVoice(it) },
                                                    onDownloadWake = { systems.downloadWakeModel() },
                                                    onWakeToggle = { on ->
                                                        if (on) withMic {
                                                            if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                                                                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                                                            }
                                                            systems.updateVoice(settings.voice.copy(wakeWord = true))
                                                        } else systems.updateVoice(settings.voice.copy(wakeWord = false))
                                                    },
                                                )
                                            },
                                        )
                                    }
                                }
                            }
                            TabBar(tab.value) { go(it) }
                        }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        live = java.lang.ref.WeakReference(this)
        asksWho = locked.value; inFront = true
        // The wake word was getting silence from a background restart: now that the app is on screen, re-arm it.
        if (com.masterchief.v2.voice.WakeWord.silenced.value) com.masterchief.v2.overlay.FloatingBubbleService.rearm(this)
        // Keep the background tidy-up and duplicate clean-up alive even if the phone stopped them.
        runCatching { com.masterchief.v2.auto.NotificationTidy.ensureListener(this) }
        runCatching { com.masterchief.v2.auto.CleanupWorker.catchUp(this) }
        // Screen control dropped while Spartan was in the background: bring it back now (with the permission).
        val ctx = applicationContext
        if (!com.masterchief.v2.auto.ScreenAccess.running() && com.masterchief.v2.auto.ScreenAccess.keepOn(ctx) &&
            com.masterchief.v2.auto.ScreenAccess.canSelfRestore(ctx)) {
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
                if (com.masterchief.v2.auto.ScreenAccess.enabledInSettings(ctx)) com.masterchief.v2.auto.ScreenAccess.heal(ctx)
                else com.masterchief.v2.auto.ScreenAccess.restore(ctx)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleOpen(intent)
    }

    private fun handleOpen(intent: Intent?) {
        // reopened from the recent apps: Android hands over the old request again (a shared file, a question already asked)
        if (intent != null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        when (intent?.getStringExtra(EXTRA_OPEN)) {
            OPEN_CORTANA -> { tab.value = Tab.CORTANA; booted.value = true }
            OPEN_CHIEF -> { tab.value = Tab.CHIEF; booted.value = true }
            else -> Tab.entries.firstOrNull { it.name == intent?.getStringExtra(EXTRA_OPEN) }?.let { tab.value = it; booted.value = true }
        }
        if (intent?.action == Intent.ACTION_SEND) handleShare(intent)
        if (intent?.getBooleanExtra(EXTRA_REARM, false) == true) {
            intent.removeExtra(EXTRA_REARM)
            com.masterchief.v2.overlay.FloatingBubbleService.rearm(this)
        }
        // Widget mic buttons, the assist gesture (long-press home / power) and the default-assistant session.
        if (intent != null && (intent.getBooleanExtra(EXTRA_LISTEN, false) || intent.action == Intent.ACTION_ASSIST || intent.action == Intent.ACTION_VOICE_COMMAND)) {
            val p = if (intent.getStringExtra(EXTRA_OPEN) == OPEN_CHIEF) Persona.CHIEF else Persona.CORTANA
            intent.removeExtra(EXTRA_LISTEN); intent.action = Intent.ACTION_MAIN
            tab.value = if (p == Persona.CHIEF) Tab.CHIEF else Tab.CORTANA; booted.value = true
            if (!locked.value) window.decorView.postDelayed({ withMic { chat.listen(p) } }, 500)
        }
        intent?.getStringExtra(EXTRA_ASK)?.takeIf { it.isNotBlank() }?.let { ask ->
            intent.getStringExtra(EXTRA_NUDGE)?.let { key ->
                com.masterchief.v2.auto.Proactive.feedback(this, key, "asked")
                getSystemService(android.app.NotificationManager::class.java).cancel(40000 + (key.hashCode() and 0xFFFF))
            }
            val chief = intent.getStringExtra(EXTRA_PERSONA) == OPEN_CHIEF
            intent.removeExtra(EXTRA_ASK); intent.removeExtra(EXTRA_NUDGE); intent.removeExtra(EXTRA_PERSONA)
            tab.value = if (chief) Tab.CHIEF else Tab.CORTANA; booted.value = true
            chat.send(if (chief) Persona.CHIEF else Persona.CORTANA, ask)
        }
    }

    /** A file or text shared from another app: hand it to Cortana. */
    private fun handleShare(intent: Intent) {
        tab.value = Tab.CORTANA; booted.value = true
        @Suppress("DEPRECATION")
        val uri = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)
        intent.action = null // don't handle twice (e.g. after rotation)
        lifecycleScope.launch {
            if (uri != null) {
                val f = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching {
                        var name = "shared_${System.currentTimeMillis()}"
                        contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                            if (c.moveToFirst()) c.getString(0)?.let { name = it }
                        }
                        if ('.' !in name) {
                            android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(contentResolver.getType(uri))?.let { name += ".$it" }
                        }
                        val out = java.io.File(com.masterchief.v2.docs.Docs.shared(this@MainActivity), name.replace('/', '_'))
                        contentResolver.openInputStream(uri)?.use { input -> out.outputStream().use { input.copyTo(it) } }
                        out.takeIf { it.length() > 0 }
                    }.getOrNull()
                }
                if (f == null) {
                    Toast.makeText(this@MainActivity, "Couldn't read that file", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                chat.send(Persona.CORTANA, "I've shared a file with you: \"${f.name}\" (path: ${f.path}). Read all of it and give me a proper analysis: what it is, the key facts and figures, and anything I should know or check" +
                    (if (text.isNullOrBlank()) "." else ". Note: $text"))
            } else if (!text.isNullOrBlank()) {
                chat.send(Persona.CORTANA, "I've shared this with you — tell me what matters:\n\n${text.take(6000)}")
            }
        }
    }

    private fun go(t: Tab) {
        if (t != tab.value) SpartanApp.instance.sounds.play(Sfx.TICK, 0.5f)
        tab.value = t
    }

    private fun toggleOverlay(on: Boolean, granted: Boolean) {
        if (on) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            if (!granted) {
                Toast.makeText(this, "Allow Spartan OS to display over other apps", Toast.LENGTH_LONG).show()
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
        }
        systems.setOverlay(on)
    }

    private fun isBatteryExempt(): Boolean =
        getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    @SuppressLint("BatteryLife")
    private fun requestBatteryExemption() {
        runCatching {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }.onFailure {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    companion object {
        const val EXTRA_OPEN = "spartan_open"
        /** Spartan's own screen is what the user is looking at, and whether it's waiting for their fingerprint. */
        @Volatile private var live: java.lang.ref.WeakReference<MainActivity>? = null
        /** The tab being shown at this moment, read from the screen itself; "" when none can be seen. */
        val tabNow: String get() = live?.get()?.let { if (!inFront || it.locked.value || !it.booted.value) "" else it.tab.value.name }.orEmpty()
        @Volatile var inFront = false
            private set
        @Volatile var asksWho = false
            private set
        const val OPEN_CORTANA = "cortana"
        const val OPEN_CHIEF = "chief"
        const val EXTRA_ASK = "spartan_ask"
        const val EXTRA_NUDGE = "spartan_nudge"
        const val EXTRA_PERSONA = "spartan_persona"
        const val EXTRA_LISTEN = "spartan_listen"
        const val EXTRA_REARM = "spartan_rearm"
    }
}

@Composable
private fun TabBar(current: Tab, onSelect: (Tab) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .drawBehind {
                drawRect(Spartan.Void.copy(alpha = 0.85f))
                drawLine(Spartan.Holo.copy(alpha = 0.5f), Offset(0f, 0f), Offset(size.width, 0f), 2f)
            }
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        Tab.entries.forEach { t ->
            val selected = t == current
            val color = when {
                !selected -> Spartan.TextDim
                t == Tab.CHIEF -> Spartan.Armor
                t == Tab.SYSTEMS -> Spartan.Visorgold
                else -> Spartan.Holo
            }
            Column(
                Modifier
                    .clickable(remember { MutableInteractionSource() }, null) { onSelect(t) }
                    .padding(horizontal = 3.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier.width(if (selected) 28.dp else 10.dp).height(3.dp)
                        .drawBehind { drawRect(color) }
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    t.label.uppercase(), color = color, maxLines = 1, softWrap = false,
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.sp, letterSpacing = 1.sp),
                )
            }
        }
    }
}
