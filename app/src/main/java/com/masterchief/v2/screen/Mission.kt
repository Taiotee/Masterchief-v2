package com.masterchief.v2.screen

import android.content.Context
import android.content.Intent
import com.masterchief.v2.MainActivity
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.ai.JobControl
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** One request in which Master Chief operates apps: progress panel, STOP, and ask-first approvals. */
object Mission {

    @Volatile var active = false
        private set
    @Volatile var stopped = false
        private set
    @Volatile var lastTyped: String = ""

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var hideJob: Job? = null
    private var pending: CompletableDeferred<Boolean>? = null
    private var bio: CompletableDeferred<Boolean>? = null

    /** Goes up with every Stop: an order given before the latest Stop never runs. */
    @Volatile var stops = 0
        private set
    private val running = java.util.concurrent.CopyOnWriteArraySet<JobControl>()

    /** What this request has really done in apps, in words, for when it's cut short. */
    @Volatile private var lastStep = ""
    private val did = java.util.concurrent.CopyOnWriteArrayList<String>()

    /** Called at the start of every request. */
    fun begin(control: JobControl) { stopped = false; lastTyped = ""; steps = 0; held = false; closeOffer(); lastStep = ""; did.clear(); running += control }

    /** The request is over, whichever way it ended. */
    fun finished(control: JobControl) { running -= control }

    /** Something that can't be undone or repeated has happened (a message went). */
    fun did(what: String) { did += what }

    /** Has this request touched anything yet? */
    val begun get() = lastStep.isNotEmpty() || did.isNotEmpty()

    /** Where a request that was cut short got to, or "" if it hadn't started. */
    fun progress(): String = listOfNotNull(
        did.takeIf { it.isNotEmpty() }?.joinToString("; ", "Already done: ", "."),
        lastStep.takeIf { it.isNotEmpty() }?.let { "The last thing I did was: ${it.trimEnd('.')}." },
    ).joinToString(" ")

    /** One Stop ends everything: the job that's running (even while it waits for an answer) and every order behind it. */
    fun stop() {
        stopped = true
        stops++
        running.forEach { it.stop() }
        pending?.complete(false)
        bio?.complete(false)
        if (active) ScreenControl.overlay?.showStep("Stopped — standing down.") {}
    }

    /** Ends only the job that's running, because it was started by misheard words. The orders behind it still count. */
    fun halt() {
        stopped = true
        running.forEach { it.stop() }
        pending?.complete(false)
        bio?.complete(false)
        ScreenControl.overlay?.hide()
    }

    /** What the job really did that can't be taken back, or "". */
    fun done(): String = did.joinToString("; ")

    private var steps = 0

    fun step(text: String) {
        if (stopped) return
        lastStep = text
        SpartanApp.instance.sounds.play(if (steps == 0) com.masterchief.v2.sound.Sfx.MISSION_START else com.masterchief.v2.sound.Sfx.STEP, if (steps == 0) 0.7f else 0.4f)
        steps++
        active = true
        hideJob?.cancel()
        ScreenControl.overlay?.showStep(text) { stop() }
        // The panel never lingers: if no further step comes for a while, it gets out of the way (the next step brings it back).
        hideJob = scope.launch { delay(IDLE_HIDE_MS); if (pending == null) ScreenControl.overlay?.hide() }
    }

    private const val IDLE_HIDE_MS = 10_000L

    /** Shows Approve / Cancel on top of the app; Approve also needs the fingerprint when that's on. */
    suspend fun approve(context: Context, title: String, body: String): Boolean {
        val overlay = ScreenControl.overlay ?: return false
        hideJob?.cancel()
        val d = CompletableDeferred<Boolean>()
        pending = d
        overlay.showApproval(title, body, onApprove = { d.complete(true) }, onCancel = { d.complete(false) })
        SpartanApp.instance.sounds.play(com.masterchief.v2.sound.Sfx.APPROVE)
        val yes = withTimeoutOrNull(180_000) { d.await() } ?: false
        pending = null
        return yes && fingerprint(context, title)
    }

    /** Asks for the fingerprint when that's on (Systems → Security). */
    private suspend fun fingerprint(context: Context, title: String): Boolean {
        val needBio = SpartanApp.instance.settings.current().security.approveWithBiometric
        if (!needBio) return true
        val b = CompletableDeferred<Boolean>()
        bio = b
        context.startActivity(
            Intent(context, ConfirmActivity::class.java)
                .putExtra(ConfirmActivity.EXTRA_TITLE, title)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        )
        val ok = withTimeoutOrNull(120_000) { b.await() } ?: false
        bio = null
        delay(700) // let the app underneath come back to the front
        return ok
    }

    // ---------------- a message waiting for the user, over the app it's typed in ----------------

    @Volatile private var offering = false

    /** This request typed a message that now waits for approval: nothing more happens on screen until then. */
    @Volatile var held = false

    /** The request has ended with a message waiting: shows it over the app. Saying yes or no does the same as the buttons. */
    fun offer(context: Context, title: String, body: String, onYes: () -> Unit, onNo: () -> Unit) {
        active = false
        val overlay = ScreenControl.overlay ?: return
        hideJob?.cancel()
        offering = true
        overlay.showApproval(
            title, body,
            onApprove = { scope.launch { if (offering && fingerprint(context, title)) { closeOffer(); onYes() } } },
            onCancel = { closeOffer(); onNo() },
        )
        hideJob = scope.launch { delay(180_000); closeOffer() }
    }

    /** The question was answered (by voice, or on the panel). */
    fun closeOffer() {
        if (!offering) return
        offering = false
        ScreenControl.overlay?.hide()
    }

    fun biometricResult(ok: Boolean) { bio?.complete(ok) }

    /** Called when the request is answered: show the outcome, then tidy up. */
    fun end(reply: String) {
        if (!active) return
        active = false
        if (!stopped && !reply.startsWith("⚠")) runCatching { com.masterchief.v2.extras.Medals.add(SpartanApp.instance, "operator") }
        SpartanApp.instance.sounds.play(
            if (stopped || reply.startsWith("⚠")) com.masterchief.v2.sound.Sfx.SESSION_END else com.masterchief.v2.sound.Sfx.MISSION_DONE
        )
        val overlay = ScreenControl.overlay ?: return
        val ctx = SpartanApp.instance
        overlay.showResult(reply, stopped || reply.startsWith("⚠")) {
            overlay.hide()
            ctx.startActivity(
                Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(MainActivity.EXTRA_OPEN, MainActivity.OPEN_CHIEF)
            )
        }
        hideJob?.cancel()
        hideJob = scope.launch { delay(3500); overlay.hide() }
    }
}
