package com.masterchief.v2.screen

import android.content.Context
import android.content.Intent
import com.masterchief.v2.MainActivity
import com.masterchief.v2.SpartanApp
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

    /** Called at the start of every request. */
    fun begin() { stopped = false; lastTyped = ""; steps = 0 }

    /** Calls the job off (the user said "stop"): the tools do nothing more and the model reports where it got to. */
    fun stop() {
        stopped = true
        pending?.complete(false)
        if (active) ScreenControl.overlay?.showStep("Stopping — standing down.") {}
    }

    private var steps = 0

    fun step(text: String) {
        SpartanApp.instance.sounds.play(if (steps == 0) com.masterchief.v2.sound.Sfx.MISSION_START else com.masterchief.v2.sound.Sfx.STEP, if (steps == 0) 0.7f else 0.4f)
        steps++
        active = true
        hideJob?.cancel()
        ScreenControl.overlay?.showStep(text) {
            stopped = true
            pending?.complete(false)
            ScreenControl.overlay?.showStep("Stopping — standing down.") {}
        }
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
        if (!yes) return false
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
        overlay.showResult(reply) {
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
