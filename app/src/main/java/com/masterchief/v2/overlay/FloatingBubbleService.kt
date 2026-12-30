package com.masterchief.v2.overlay

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.masterchief.v2.MainActivity
import com.masterchief.v2.R
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.conversation.Persona
import com.masterchief.v2.data.PortraitStore
import com.masterchief.v2.data.SpartanSettings
import com.masterchief.v2.sound.Sfx
import com.masterchief.v2.ui.components.HoloState
import com.masterchief.v2.voice.VoiceIn
import com.masterchief.v2.voice.WakeWord
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Spartan OS presence: keeps the floating Cortana / Master Chief icons over every app
 * and runs the offline wake word. Saying "Cortana" or "Chief" starts a hands-free
 * exchange shown in a caption card and answered by voice.
 */
class FloatingBubbleService : Service() {

    private lateinit var wm: WindowManager
    private val app get() = SpartanApp.instance
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main + com.masterchief.v2.update.CrashWatch.guard {
        android.os.Handler(android.os.Looper.getMainLooper()).post { runCatching { app.voice.stop(); hideCaption() } }
    })

    private val bubbles = mutableMapOf<Persona, BubbleView>()
    private var closeTarget: CloseTargetView? = null
    private var caption: CaptionView? = null
    private var captionHide: Job? = null
    /** Swiped away: stay out of sight until this conversation is over. */
    private var captionSwiped = false

    private var settings = SpartanSettings()
    private var busy = false
    private var rejects = listOf<Long>()
    @Volatile private var confirming = false
    @Volatile private var cancelled = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        startInForeground(withMic = false)
        WakeWord.refresh(this)
        WakeWord.resumer = { applyWake() }
        scope.launch {
            app.settings.settings.collect { s ->
                settings = s
                applyBubbles()
                applyWake()
                if (!wantBubbles() && !wantWake() && !com.masterchief.v2.voice.Listening.isPaused()) stopSelf()
            }
        }
        scope.launch { PortraitStore.version.collect { if (bubbles.isNotEmpty()) rebuildBubbles() } }
        // Screen control watchdog: the phone can switch it off when it closes Spartan in the background.
        scope.launch(Dispatchers.Default) {
            while (true) {
                delay(30_000)
                runCatching { com.masterchief.v2.auto.ScreenAccess.watch(this@FloatingBubbleService) }
            }
        }
        com.masterchief.v2.voice.Listening.load(this)
        scope.launch {
            com.masterchief.v2.voice.Listening.pausedUntil.collectLatest { until ->
                applyWake()
                refreshNotification()
                val wait = until - System.currentTimeMillis()
                if (wait > 0) {
                    delay(wait + 500)
                    applyWake()
                    refreshNotification()
                    if (!wantBubbles() && !wantWake()) stopSelf()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.getBooleanExtra(EXTRA_BOOT, false) == true) winMicAfterRestart()
        when (intent?.action) {
            ACTION_REARM -> {
                // started again while Spartan has a window on screen: Android now lets this service use the microphone
                holdWake = false
                startInForeground(withMic = wantWake())   // answers this start at once, now with the microphone allowed
                if (WakeWord.isListening) WakeWord.stop()
                applyWake()
                scope.launch { delay(4000); hideAnchor() }
            }
            ACTION_HIDE -> hideIcons()
            ACTION_TALK -> scope.launch { converse(Persona.CORTANA) }
            ACTION_PAUSE -> scope.launch { app.sounds.play(Sfx.TICK); com.masterchief.v2.voice.Listening.stop(this@FloatingBubbleService, 60) }
            ACTION_RESUME -> scope.launch { app.sounds.play(Sfx.WAKE); com.masterchief.v2.voice.Listening.start(this@FloatingBubbleService) }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        WakeWord.resumer = null
        WakeWord.stop()
        scope.cancel()
        bubbles.values.forEach { runCatching { wm.removeView(it) } }
        bubbles.clear()
        listOfNotNull(closeTarget, caption).forEach { runCatching { wm.removeView(it) } }
        hideAnchor()
        super.onDestroy()
    }

    // ---------------- state ----------------

    private fun canOverlay() = Settings.canDrawOverlays(this)
    private fun hasMic() = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    private fun wantBubbles() = settings.overlayOn && canOverlay()
    private fun wantWake() = settings.voice.wakeWord && hasMic() && !com.masterchief.v2.voice.Listening.isPaused()

    private fun applyBubbles() {
        if (wantBubbles() && bubbles.isEmpty()) rebuildBubbles()
        if (!wantBubbles() && bubbles.isNotEmpty()) {
            bubbles.values.forEach { runCatching { wm.removeView(it) } }
            bubbles.clear()
        }
    }

    /** True while waiting to win the microphone back after a restart (listening before that would hear only silence). */
    private var holdWake = false
    private var anchor: View? = null

    /**
     * After a restart Android starts this service in the background, where it may not use the microphone. A service
     * started while its app has a window on screen may. So: put a tiny invisible window up, start the service again
     * (from the service itself, now "visible"), then start listening.
     */
    private fun winMicAfterRestart() {
        if (!canOverlay()) return   // without "display over other apps" the first time Spartan is opened arms it
        holdWake = true
        scope.launch {
            delay(1500)
            showAnchor()
            delay(500)
            runCatching { startForegroundService(Intent(this@FloatingBubbleService, FloatingBubbleService::class.java).setAction(ACTION_REARM)) }
                .onFailure { holdWake = false; hideAnchor(); applyWake() }
            delay(15_000)
            if (holdWake) { holdWake = false; hideAnchor(); applyWake() }   // never stay deaf
        }
    }

    private fun showAnchor() {
        if (anchor != null || !canOverlay()) return
        val v = View(this).apply { setBackgroundColor(android.graphics.Color.TRANSPARENT) }
        val params = WindowManager.LayoutParams(
            1, 1,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }
        if (runCatching { wm.addView(v, params) }.isSuccess) anchor = v
    }

    private fun hideAnchor() {
        anchor?.let { runCatching { wm.removeView(it) } }
        anchor = null
    }

    private fun applyWake() {
        if (busy || holdWake) return
        WakeWord.refresh(this)
        if (wantWake() && WakeWord.state.value == WakeWord.ModelState.Ready) {
            val lock = com.masterchief.v2.voice.VoicePrint.lockFor(this, settings.security)
            if (WakeWord.isListening && (WakeWord.activeLockKey != lock?.key || WakeWord.activeTrial != settings.voice.wakeTrial)) WakeWord.stop()
            if (!WakeWord.isListening) {
                startInForeground(withMic = true)
                WakeWord.start(
                    this,
                    onWake = { p -> scope.launch { converse(p) } },
                    onError = { scope.launch { delay(8000); applyWake() } },   // e.g. mic briefly busy: try again
                    onSilenced = { blocked -> micBlockedNotice(blocked) },
                    lock = lock,
                    trial = settings.voice.wakeTrial,
                    onRejected = { d, lim ->
                        app.sounds.play(Sfx.TICK)
                        val now = System.currentTimeMillis()
                        rejects = rejects.filter { now - it < 90_000L } + now
                        if (rejects.size >= 2) {
                            val pct = ((1 - d) * 100).toInt().coerceIn(0, 100)
                            val need = ((1 - lim) * 100).toInt().coerceIn(0, 100)
                            showCaption(Persona.CORTANA, "VOICE NOT RECOGNISED", "Match $pct% — needs $need%. Tap to open, then set Strictness lower (Systems → Security & privacy) or re-record.")
                            hideCaptionLater(6000)
                        }
                    },
                )
            }
        } else if (WakeWord.isListening) {
            WakeWord.stop()
            startInForeground(withMic = false)
        }
    }

    // ---------------- hands-free conversation ----------------

    private suspend fun converse(p: Persona) {
        if (busy) return
        if (!hasMic()) { openApp(p); return }
        busy = true
        captionSwiped = false
        WakeWord.stop()
        bubbles[p]?.active = true
        // earbuds' mic first (if chosen), so the chime means it's ready
        if (settings.voice.mic != com.masterchief.v2.voice.MicRoute.PHONE) showCaption(p, "CONNECTING THE BLUETOOTH MIC", "")
        val micNote = com.masterchief.v2.voice.MicRoute.start(this, settings.voice.mic, keep = true) { showCaption(p, "MICROPHONE", it) }
        if (micNote != null) { showCaption(p, "MICROPHONE", micNote); delay(1800) }
        val micLine = scope.launch { com.masterchief.v2.voice.MicRoute.now.collect { if (it.isNotBlank() && captionIdle) showCaption(p, captionStatus, "") } }
        if (com.masterchief.v2.voice.MicRoute.chimeNow()) app.sounds.play(Sfx.WAKE)
        app.sounds.haptic()
        val name = if (p == Persona.CORTANA) "Cortana" else "Chief"
        var turn = 0
        var followUntil = 0L
        // Natural conversation: one open mic, so nothing said while/after the reply is lost.
        val live = com.masterchief.v2.voice.LiveEar.usable(this, settings.voice)
        var next: VoiceIn.Result? = null
        var lastReply = ""
        try {
            // Live conversation (Gemini Live): a continuous two-way voice stream, like a phone call.
            if (com.masterchief.v2.voice.LiveTalk.usable(this, settings.voice)) {
                app.conversation.setHolo(p, HoloState.LISTENING)
                showCaption(p, "LIVE · LISTENING", "")
                var said = ""
                var replying = ""
                val ran = com.masterchief.v2.voice.LiveTalk.converse(this, p, settings.voice, object : com.masterchief.v2.voice.LiveTalk.Ui {
                    override fun phase(ph: com.masterchief.v2.voice.LiveTalk.Phase) {
                        app.conversation.setHolo(p, when (ph) {
                            com.masterchief.v2.voice.LiveTalk.Phase.LISTENING -> HoloState.LISTENING
                            com.masterchief.v2.voice.LiveTalk.Phase.THINKING -> HoloState.THINKING
                            com.masterchief.v2.voice.LiveTalk.Phase.SPEAKING -> HoloState.SPEAKING
                        })
                        when (ph) {
                            com.masterchief.v2.voice.LiveTalk.Phase.LISTENING -> { said = ""; showCaption(p, "LIVE · LISTENING · TALK ANY TIME", "") }
                            com.masterchief.v2.voice.LiveTalk.Phase.THINKING -> showCaption(p, "LIVE · WORKING", said)
                            com.masterchief.v2.voice.LiveTalk.Phase.SPEAKING -> { replying = ""; showCaption(p, "LIVE · TALK TO INTERRUPT", "") }
                        }
                    }
                    override fun user(text: String) { said = text; showCaption(p, "LIVE · LISTENING", text) }
                    override fun reply(text: String) { replying = text; showCaption(p, "LIVE · TALK TO INTERRUPT", text) }
                    override fun status(text: String) { if (text.isNotBlank()) showCaption(p, "LIVE", text) }
                })
                app.conversation.setHolo(p, HoloState.IDLE)
                if (!ran && !settings.voice.liveFallback) {
                    app.sounds.play(Sfx.ERROR)
                    showCaption(p, if (com.masterchief.v2.voice.LiveTalk.dropped) "GEMINI LIVE STOPPED" else "GEMINI LIVE COULDN'T START", "${com.masterchief.v2.voice.LiveTalk.lastError}. Try again, or choose the standard engine in Systems → Voice & sound → Voice.")
                    hideCaptionLater(6000)
                    return
                }
                if (!ran) {
                    // say so out loud, then carry on listening the standard way
                    val say = com.masterchief.v2.voice.LiveTalk.handover()
                    showCaption(p, "SWITCHING TO STANDARD", "$say (${com.masterchief.v2.voice.LiveTalk.lastError.take(120)})")
                    com.masterchief.v2.voice.Loud.answering(this) { app.voice.speak(p, say, settings.voice) }
                }
                if (ran) {
                    app.sounds.play(Sfx.SESSION_END, 0.5f)
                    showCaption(p, "STANDING BY", "Say “$name” when you need me.")
                    hideCaptionLater(1800)
                    return
                }
            } else if (settings.voice.liveVoice && !settings.voice.liveFallback && !com.masterchief.v2.local.Offline.noInternet(this)) {
                app.sounds.play(Sfx.ERROR)
                showCaption(p, "GEMINI LIVE CAN'T START", "${com.masterchief.v2.voice.LiveTalk.whyNot(this)}. Or choose the standard engine in Systems → Voice & sound → Voice.")
                hideCaptionLater(6000)
                return
            }
            // One wake word opens a conversation: keep listening after each reply until the user goes quiet.
            session@ while (true) {
                val following = turn > 0
                app.conversation.setHolo(p, HoloState.LISTENING)
                val heardAlready = next
                next = null
                if (heardAlready == null) showCaption(p, if (following) "LISTENING · OR STAY QUIET TO END" else if (com.masterchief.v2.local.Offline.noInternet(this)) "NO INTERNET · SAY A COMMAND" else "LISTENING", "")
                val r = heardAlready ?: if (live) {
                    com.masterchief.v2.voice.LiveEar.listen(
                        this,
                        waitMs = if (!following) 8000L else maxOf(3000L, followUntil - System.currentTimeMillis()),
                        ignoreMs = if (!following) 350L else 0L,   // the chime
                        lastReply = lastReply,
                        onPartial = { showCaption(p, "LISTENING", it) },
                        onProcessing = { showCaption(p, "HEARING", it) },
                    )
                } else {
                    delay(if (following) 150 else 300) // let the chime finish before the mic opens
                    VoiceIn.listen(this, onPartial = { showCaption(p, "LISTENING", it) }).let { if (it is VoiceIn.Result.Heard && com.masterchief.v2.voice.VoiceId.check(this) != null) it.copy(sure = false) else it }
                }
                when (r) {
                    VoiceIn.Result.Nothing -> {
                        if (following && System.currentTimeMillis() < followUntil) continue@session
                        app.conversation.setHolo(p, HoloState.IDLE)
                        if (following) app.sounds.play(Sfx.SESSION_END, 0.5f)
                        showCaption(p, "STANDING BY", if (following) "Say “$name” when you need me." else "Didn't catch that.")
                        hideCaptionLater(1800)
                        break@session
                    }
                    is VoiceIn.Result.Failed -> {
                        app.conversation.setHolo(p, HoloState.IDLE)
                        if (following) { hideCaption(); break@session }
                        app.sounds.play(Sfx.ERROR)
                        showCaption(p, "ERROR", r.reason)
                        hideCaptionLater(3500)
                        break@session
                    }
                    is VoiceIn.Result.Heard -> {
                        if (following && com.masterchief.v2.voice.BargeIn.isGoodbye(r.text) && !com.masterchief.v2.messages.MessageGate.answeredBy(r.text) && !com.masterchief.v2.local.Offline.answeredBy(r.text)) {
                            app.conversation.setHolo(p, HoloState.IDLE)
                            app.sounds.play(Sfx.SESSION_END, 0.6f)
                            showCaption(p, "STANDING BY", "Say “$name” when you need me.")
                            hideCaptionLater(1800)
                            break@session
                        }
                        if (!following && settings.voice.confirmHandsFree) {
                            // Show exactly what was heard, with a moment to cancel it.
                            cancelled = false
                            confirming = true
                            app.sounds.play(Sfx.TICK)
                            for (left in 3 downTo 1) {
                                showCaption(p, "HEARD · TAP TO CANCEL ($left)", "“${r.text}”")
                                delay(800)
                                if (cancelled) break
                            }
                            confirming = false
                            if (cancelled) {
                                app.conversation.setHolo(p, HoloState.IDLE)
                                showCaption(p, "CANCELLED", "“${r.text}”")
                                hideCaptionLater(1500)
                                break@session
                            }
                        }
                        val cmd = com.masterchief.v2.voice.Listening.parse(r.text)
                        if (cmd != null) {
                            val say = when (cmd) {
                                is com.masterchief.v2.voice.Listening.Command.Stop -> com.masterchief.v2.voice.Listening.stop(this, cmd.minutes)
                                com.masterchief.v2.voice.Listening.Command.Start -> com.masterchief.v2.voice.Listening.start(this)
                                is com.masterchief.v2.voice.Listening.Command.VoiceMatch -> { if (!r.sure && !cmd.on) "I need to be sure it's you before I do that. Say it in a longer sentence, or switch it off in Systems, Security and privacy." else com.masterchief.v2.voice.Listening.setVoiceMatch(this, cmd.on) }
                                com.masterchief.v2.voice.Listening.Command.NotMe -> com.masterchief.v2.voice.VoicePrint.markNotMe(this)
                            }
                            app.conversation.note(p, say)
                            showCaption(p, "STANDING BY", say)
                            app.conversation.setHolo(p, HoloState.SPEAKING)
                            com.masterchief.v2.voice.Loud.answering(this) { app.voice.speak(p, say.substringBefore(" Long-press"), settings.voice) }
                            app.conversation.setHolo(p, HoloState.IDLE)
                            hideCaptionLater(3500)
                            break@session
                        }
                        showCaption(p, "PROCESSING", "“${r.text}”")
                        val reply = app.conversation.ask(p, r.text, speak = false, byUser = true, sure = r.sure)
                        if (reply.isBlank()) break@session
                        // a message was read out: always wait for the answer
                        val follow = com.masterchief.v2.local.Offline.followUp(reply, com.masterchief.v2.messages.MessageGate.followUp(reply, settings.voice.followUpSeconds))
                        showCaption(p, "TRANSMITTING · TALK TO INTERRUPT", reply)
                        app.conversation.setHolo(p, HoloState.SPEAKING)
                        val aloud = com.masterchief.v2.voice.Loud.spoken(this, r.text, reply)
                        if (live) {
                            val (heard, interrupted) = com.masterchief.v2.voice.LiveEar.speakThenListen(
                                this, app.voice, p, aloud, settings.voice, sure = r.sure,
                                waitMs = if (follow <= 0) 0L else follow * 1000L,
                                onListening = {
                                    app.conversation.setHolo(p, HoloState.LISTENING)
                                    showCaption(p, "LISTENING · OR STAY QUIET TO END", "")
                                },
                                onPartial = { showCaption(p, "LISTENING", it) },
                                onProcessing = { showCaption(p, "HEARING", it) },
                            )
                            turn++
                            lastReply = reply
                            when {
                                heard is VoiceIn.Result.Heard && interrupted && com.masterchief.v2.voice.BargeIn.isJustStop(heard.text) -> {
                                    followUntil = System.currentTimeMillis() + 10_000L
                                    continue@session
                                }
                                heard is VoiceIn.Result.Heard -> { next = heard; continue@session }
                                interrupted -> { followUntil = System.currentTimeMillis() + 10_000L; continue@session }
                                else -> {
                                    app.conversation.setHolo(p, HoloState.IDLE)
                                    if (follow > 0) {
                                        app.sounds.play(Sfx.SESSION_END, 0.5f)
                                        showCaption(p, "STANDING BY", "Say “$name” when you need me.")
                                        hideCaptionLater(1800)
                                    } else hideCaptionLater(4000)
                                    break@session
                                }
                            }
                        }
                        val out = com.masterchief.v2.voice.BargeIn.speak(this, app.voice, p, aloud, settings.voice, r.sure)
                        app.conversation.setHolo(p, HoloState.IDLE)
                        turn++
                        if (out is com.masterchief.v2.voice.BargeIn.Outcome.Interrupted) {
                            app.sounds.play(Sfx.INTERRUPT)
                            followUntil = System.currentTimeMillis() + 10_000L
                            continue@session
                        }
                        if (follow <= 0) { hideCaptionLater(4000); break@session }
                        followUntil = System.currentTimeMillis() + follow * 1000L
                    }
                }
            }
        } finally {
            micLine.cancel()
            com.masterchief.v2.voice.MicRoute.stop(this)
            bubbles[p]?.active = false
            busy = false; captionSwiped = false
            applyWake()
        }
    }

    /** The caption is waiting for the user to speak: it shows which microphone is listening. */
    private var captionIdle = false
    private var captionStatus = ""

    private fun showCaption(p: Persona, status: String, text: String) {
        if (!canOverlay() || captionSwiped) return
        captionHide?.cancel()
        captionStatus = status
        captionIdle = text.isBlank() && "LISTENING" in status
        val view = caption ?: CaptionView(this).also { v ->
            val dm = resources.displayMetrics
            val params = WindowManager.LayoutParams(
                dm.widthPixels - (dm.density * 32).toInt(),
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = (dm.density * 40).toInt()
            }
            v.setOnClickListener {
                if (confirming) { cancelled = true; return@setOnClickListener }
                app.voice.stop(); com.masterchief.v2.voice.LiveTalk.end(); hideCaption(); openApp(p)
            }
            wm.addView(v, params)
            swipeAway(v, params)
            caption = v
        }
        view.show(p, status, if (captionIdle) com.masterchief.v2.voice.MicRoute.line() else text)
    }

    /**
     * Swipe or flick the caption away in any direction; the conversation carries on and it stays hidden until
     * the conversation ends. The whole banner window moves with the finger. A plain tap still works as before.
     */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun swipeAway(v: View, params: WindowManager.LayoutParams) {
        val slop = android.view.ViewConfiguration.get(this).scaledTouchSlop
        val fling = resources.displayMetrics.density * 450   // px per second
        val homeX = params.x; val homeY = params.y
        var x0 = 0f; var y0 = 0f; var dragging = false
        var tracker: android.view.VelocityTracker? = null
        fun place(dx: Float, dy: Float) {
            params.x = homeX + dx.toInt(); params.y = homeY + dy.toInt()
            v.alpha = 1f - (maxOf(abs(dx) / v.width.coerceAtLeast(1), abs(dy) / (v.height * 1.5f).coerceAtLeast(1f))).coerceIn(0f, 0.85f)
            runCatching { wm.updateViewLayout(v, params) }
        }
        fun animateTo(tx: Float, ty: Float, gone: Boolean) {
            val sx = (params.x - homeX).toFloat(); val sy = (params.y - homeY).toFloat()
            android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                duration = if (gone) 170 else 140
                addUpdateListener { val f = it.animatedValue as Float; if (v.isAttachedToWindow) place(sx + (tx - sx) * f, sy + (ty - sy) * f) }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        if (gone) {
                            captionSwiped = busy; captionHide?.cancel()
                            if (caption === v) hideCaption() else runCatching { wm.removeView(v) }
                        } else { params.x = homeX; params.y = homeY; v.alpha = 1f; runCatching { wm.updateViewLayout(v, params) } }
                    }
                })
                start()
            }
        }
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    x0 = e.rawX; y0 = e.rawY; dragging = false
                    tracker?.recycle(); tracker = android.view.VelocityTracker.obtain().also { it.addMovement(e) }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    tracker?.addMovement(e)
                    val dx = e.rawX - x0; val dy = e.rawY - y0
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) { dragging = true; captionHide?.cancel() }
                    if (dragging) { if (abs(dx) >= abs(dy)) place(dx, 0f) else place(0f, dy) }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    tracker?.addMovement(e)
                    tracker?.computeCurrentVelocity(1000)
                    val vx = tracker?.xVelocity ?: 0f; val vy = tracker?.yVelocity ?: 0f
                    tracker?.recycle(); tracker = null
                    if (!dragging) {
                        if (e.actionMasked == MotionEvent.ACTION_UP) view.performClick()
                    } else {
                        val dx = (params.x - homeX).toFloat(); val dy = (params.y - homeY).toFloat()
                        val sideways = dx != 0f
                        val gone = if (sideways) abs(dx) > view.width / 5f || (abs(vx) > fling && kotlin.math.sign(vx) == kotlin.math.sign(dx))
                                   else abs(dy) > view.height / 3f || (abs(vy) > fling && kotlin.math.sign(vy) == kotlin.math.sign(dy))
                        if (gone) {
                            app.sounds.play(Sfx.TICK, 0.4f)
                            if (sideways) animateTo(kotlin.math.sign(dx) * resources.displayMetrics.widthPixels, 0f, true)
                            else animateTo(0f, kotlin.math.sign(dy) * view.height * 2f, true)
                        } else animateTo(0f, 0f, false)
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun hideCaptionLater(ms: Long) {
        captionHide?.cancel()
        captionHide = scope.launch { delay(ms); hideCaption() }
    }

    private fun hideCaption() {
        caption?.let { runCatching { wm.removeView(it) } }
        caption = null
    }

    private fun openApp(p: Persona) {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_OPEN, if (p == Persona.CHIEF) MainActivity.OPEN_CHIEF else MainActivity.OPEN_CORTANA)
        )
    }

    /**
     * Android gives a listener restarted in the background (ColorOS often kills and restarts it) nothing but silence.
     * Say so, instead of quietly not hearing: opening Spartan OS re-arms the microphone.
     */
    private fun micBlockedNotice(blocked: Boolean) {
        val nm = getSystemService(NotificationManager::class.java)
        if (!blocked) { nm.cancel(MIC_BLOCKED_ID); return }
        val ch = com.masterchief.v2.sound.Tones.channel(this, "mic_blocked", "Wake word problems", NotificationManager.IMPORTANCE_DEFAULT, Sfx.NUDGE)
        val open = PendingIntent.getActivity(
            this, 9, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_REARM, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        nm.notify(
            MIC_BLOCKED_ID,
            NotificationCompat.Builder(this, ch).setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle("Cortana can't hear you right now")
                .setContentText("Android blocked the microphone in the background. Tap to re-arm the wake word.")
                .setStyle(NotificationCompat.BigTextStyle().bigText("Android blocked the microphone in the background (this happens after ColorOS restarts Spartan OS, or if the microphone privacy switch is off). Tap to re-arm the wake word."))
                .setContentIntent(open).setAutoCancel(true).build()
        )
    }

    // ---------------- foreground notification ----------------

    private fun refreshNotification() = startInForeground(withMic = WakeWord.isListening)

    private fun startInForeground(withMic: Boolean) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Spartan OS presence", NotificationManager.IMPORTANCE_MIN).apply {
                description = "Keeps Cortana and Master Chief available"
                setShowBadge(false)
            }
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Spartan OS online")
            .setContentText(
                when {
                    withMic -> "Listening for “Cortana” or “Chief”"
                    com.masterchief.v2.voice.Listening.isPaused() -> "Listening paused until ${com.masterchief.v2.voice.Listening.untilText()}"
                    else -> "Cortana and Master Chief are standing by"
                }
            )
            .setOngoing(true)
            .setContentIntent(open)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .addAction(0, "Talk", PendingIntent.getService(this, 2, Intent(this, FloatingBubbleService::class.java).setAction(ACTION_TALK), PendingIntent.FLAG_IMMUTABLE))
            .addAction(0, "Hide icons", PendingIntent.getService(this, 1, Intent(this, FloatingBubbleService::class.java).setAction(ACTION_HIDE), PendingIntent.FLAG_IMMUTABLE))
            .apply {
                if (withMic) addAction(0, "Pause 1 h", PendingIntent.getService(this@FloatingBubbleService, 3, Intent(this@FloatingBubbleService, FloatingBubbleService::class.java).setAction(ACTION_PAUSE), PendingIntent.FLAG_IMMUTABLE))
                else if (com.masterchief.v2.voice.Listening.isPaused()) addAction(0, "Resume listening", PendingIntent.getService(this@FloatingBubbleService, 4, Intent(this@FloatingBubbleService, FloatingBubbleService::class.java).setAction(ACTION_RESUME), PendingIntent.FLAG_IMMUTABLE))
            }
        val notification: Notification = builder.build()
        var type = 0
        if (Build.VERSION.SDK_INT >= 34) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        if (withMic && Build.VERSION.SDK_INT >= 30) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        runCatching { ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type) }
            .onFailure { ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, 0) }
    }

    // ---------------- floating icons ----------------

    private fun hideIcons() {
        app.sounds.play(Sfx.TICK)
        scope.launch { app.settings.setOverlay(false) }
    }

    private fun rebuildBubbles() {
        val positions = Persona.entries.associateWith { p ->
            bubbles[p]?.let { (it.layoutParams as WindowManager.LayoutParams).let { lp -> lp.x to lp.y } }
        }
        bubbles.values.forEach { runCatching { wm.removeView(it) } }
        bubbles.clear()
        if (!wantBubbles()) return
        addBubble(Persona.CORTANA, positions[Persona.CORTANA])
        addBubble(Persona.CHIEF, positions[Persona.CHIEF])
    }

    private fun showCloseTarget(show: Boolean) {
        val size = (resources.displayMetrics.density * 76).toInt()
        if (show && closeTarget == null) {
            val v = CloseTargetView(this)
            val p = WindowManager.LayoutParams(
                size, size,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = (resources.displayMetrics.density * 72).toInt()
            }
            wm.addView(v, p)
            closeTarget = v
        } else if (!show) {
            closeTarget?.let { runCatching { wm.removeView(it) } }
            closeTarget = null
        }
    }

    private fun overCloseTarget(rawX: Float, rawY: Float): Boolean {
        val dm = resources.displayMetrics
        val cx = dm.widthPixels / 2f
        val cy = dm.heightPixels - dm.density * (72 + 38)
        val dx = rawX - cx
        val dy = rawY - cy
        return dx * dx + dy * dy < (dm.density * 70) * (dm.density * 70)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun addBubble(p: Persona, start: Pair<Int, Int>?) {
        val chief = p == Persona.CHIEF
        val sizePx = (resources.displayMetrics.density * 72).toInt()
        val view = BubbleView(this, chief)
        val params = WindowManager.LayoutParams(
            sizePx, sizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = start?.first ?: (resources.displayMetrics.widthPixels - sizePx)
            y = start?.second ?: (if (chief) 620 else 420)
        }

        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        var downAt = 0L
        view.setOnTouchListener { v, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = params.x; startY = params.y
                    moved = false; downAt = System.currentTimeMillis()
                    (v as BubbleView).active = true
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!moved && (abs(dx) > 12 || abs(dy) > 12)) {
                        moved = true
                        showCloseTarget(true)
                    }
                    if (moved) {
                        params.x = startX + dx.toInt()
                        params.y = startY + dy.toInt()
                        wm.updateViewLayout(v, params)
                        closeTarget?.hot = overCloseTarget(e.rawX, e.rawY)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!busy) (v as BubbleView).active = false
                    val drop = moved && overCloseTarget(e.rawX, e.rawY)
                    showCloseTarget(false)
                    when {
                        drop -> hideIcons()
                        moved -> {
                            val w = resources.displayMetrics.widthPixels
                            params.x = if (params.x + sizePx / 2 < w / 2) 0 else w - sizePx
                            wm.updateViewLayout(v, params)
                        }
                        e.action == MotionEvent.ACTION_UP -> {
                            // Long press = talk hands-free; tap = open the chat.
                            if (System.currentTimeMillis() - downAt > 450 && hasMic()) {
                                scope.launch { converse(p) }
                            } else {
                                app.sounds.play(if (chief) Sfx.CHIEF else Sfx.WAKE)
                                app.sounds.haptic()
                                openApp(p)
                            }
                        }
                    }
                    true
                }
                else -> false
            }
        }
        wm.addView(view, params)
        bubbles[p] = view
    }

    companion object {
        private const val CHANNEL = "spartan_presence"
        private const val NOTIFICATION_ID = 117
        const val ACTION_HIDE = "com.masterchief.v2.HIDE_ICONS"
        const val ACTION_TALK = "com.masterchief.v2.TALK"
        const val ACTION_PAUSE = "com.masterchief.v2.PAUSE_LISTENING"
        const val ACTION_RESUME = "com.masterchief.v2.RESUME_LISTENING"

        const val ACTION_REARM = "com.masterchief.v2.REARM_MIC"
        private const val EXTRA_BOOT = "boot"

        /** [boot]: started by the phone after a restart, not by the user — the microphone has to be won back. */
        fun start(context: Context, boot: Boolean = false) {
            context.startForegroundService(Intent(context, FloatingBubbleService::class.java).putExtra(EXTRA_BOOT, boot))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, FloatingBubbleService::class.java))
        }

        private const val MIC_BLOCKED_ID = 57001

        /** Restarts the service while the app is on screen, so Android lets it use the microphone again. */
        fun rearm(context: Context) {
            WakeWord.stop()
            context.stopService(Intent(context, FloatingBubbleService::class.java))
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ runCatching { start(context) } }, 600)
            context.getSystemService(NotificationManager::class.java).cancel(MIC_BLOCKED_ID)
        }
    }
}
