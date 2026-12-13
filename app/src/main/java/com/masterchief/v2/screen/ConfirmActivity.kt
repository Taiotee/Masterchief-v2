package com.masterchief.v2.screen

import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import com.masterchief.v2.security.Biometrics

/** A see-through screen that only shows the fingerprint prompt for a mission step, then gets out of the way. */
class ConfirmActivity : FragmentActivity() {

    private var done = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val title = intent.getStringExtra(EXTRA_TITLE) ?: "Confirm"
        Biometrics.authenticate(
            this, "Approve: $title", "Verify it's you",
            onOk = { finishWith(true) },
            onFail = { finishWith(false) },
        )
    }

    private fun finishWith(ok: Boolean) {
        if (done) return
        done = true
        Mission.biometricResult(ok)
        finish()
        overridePendingTransition(0, 0)
    }

    override fun onDestroy() {
        if (!done) Mission.biometricResult(false)
        super.onDestroy()
    }

    companion object {
        const val EXTRA_TITLE = "title"
    }
}
