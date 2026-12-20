package com.omnifiles.feature.vault

import android.content.Context
import android.content.ContextWrapper
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

internal fun Context.findFragmentActivity(): FragmentActivity? {
    var c: Context = this
    while (c is ContextWrapper) { if (c is FragmentActivity) return c; c = c.baseContext }
    return null
}

/**
 * Fingerprint / face / screen-lock PIN. This is an app lock in front of the vault; the files themselves are protected by
 * AES-256-GCM keys that live in the Android Keystore. A device without any screen lock can't use the vault.
 */
internal fun authenticate(activity: FragmentActivity, onResult: (ok: Boolean, error: String?) -> Unit) {
    val allowed = BIOMETRIC_WEAK or DEVICE_CREDENTIAL
    if (BiometricManager.from(activity).canAuthenticate(allowed) != BiometricManager.BIOMETRIC_SUCCESS) {
        onResult(false, "Set a screen lock or fingerprint in Android settings to use the vault.")
        return
    }
    val prompt = BiometricPrompt(
        activity, ContextCompat.getMainExecutor(activity),
        object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onResult(true, null)
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) = onResult(false, errString.toString())
        },
    )
    prompt.authenticate(
        BiometricPrompt.PromptInfo.Builder().setTitle("Unlock your private vault").setAllowedAuthenticators(allowed).build()
    )
}
