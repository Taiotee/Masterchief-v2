package com.masterchief.v2.security

import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/** Fingerprint (or face unlock where the phone allows apps to use it), with the screen PIN as backup. */
object Biometrics {

    private const val AUTH = BIOMETRIC_WEAK or DEVICE_CREDENTIAL

    /** null when ready; otherwise what's missing. */
    fun problem(context: Context): String? = when (BiometricManager.from(context).canAuthenticate(AUTH)) {
        BiometricManager.BIOMETRIC_SUCCESS -> null
        BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> "No fingerprint or screen lock set up on this phone (Settings → Fingerprint, face & password)"
        BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE, BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> "Fingerprint sensor unavailable"
        else -> "Biometrics unavailable"
    }

    /** Which identity checks the phone offers, for display. */
    fun describe(context: Context): String {
        val m = BiometricManager.from(context)
        val strong = m.canAuthenticate(BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
        val weak = m.canAuthenticate(BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS
        return when {
            strong && weak -> "Fingerprint ready (face unlock too, if your phone shares it with apps) · PIN backup"
            strong || weak -> "Fingerprint ready · PIN backup"
            m.canAuthenticate(DEVICE_CREDENTIAL) == BiometricManager.BIOMETRIC_SUCCESS -> "Screen PIN only — add a fingerprint in phone Settings"
            else -> "Not available — set a screen lock and fingerprint in phone Settings"
        }
    }

    fun authenticate(
        activity: FragmentActivity,
        title: String,
        subtitle: String? = null,
        onOk: () -> Unit,
        onFail: (String) -> Unit = {},
    ) {
        if (problem(activity) != null) { onFail(problem(activity)!!); return }
        val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onOk()
            override fun onAuthenticationError(code: Int, msg: CharSequence) = onFail(msg.toString())
        })
        prompt.authenticate(
            BiometricPrompt.PromptInfo.Builder()
                .setTitle(title)
                .apply { subtitle?.let(::setSubtitle) }
                .setAllowedAuthenticators(AUTH)
                .build()
        )
    }
}
