package com.zenread.feature.library

import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/**
 * Returns an action that opens the private shelf: right away when [locked] is off or the device
 * has no screen lock, otherwise after the system's screen-lock check (fingerprint, face, PIN,
 * pattern or password). Cancelling or failing leaves the shelf closed.
 */
@Composable
internal fun rememberPrivateShelfOpener(locked: Boolean, onOpen: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val title = stringResource(R.string.library_private_unlock_title)
    val subtitle = stringResource(R.string.library_private_unlock_subtitle)
    val open by rememberUpdatedState(onOpen)
    return {
        val activity = context.findFragmentActivity()
        if (!locked || activity == null || !canCheckScreenLock(activity)) {
            open()
        } else {
            val prompt = BiometricPrompt(
                activity,
                ContextCompat.getMainExecutor(activity),
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = open()
                },
            )
            prompt.authenticate(
                BiometricPrompt.PromptInfo.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setAllowedAuthenticators(AUTHENTICATORS)
                    .build(),
            )
        }
    }
}

/**
 * Biometrics or the device credential. Android 9–10 cannot combine a device credential with
 * "strong" biometrics but can with "weak"; below 9 androidx.biometric falls back to the
 * keyguard's own confirmation screen.
 */
private const val AUTHENTICATORS = BIOMETRIC_WEAK or DEVICE_CREDENTIAL

/** False when the device has no screen lock at all, so there is nothing to check against. */
private fun canCheckScreenLock(context: Context): Boolean {
    val manager = BiometricManager.from(context)
    if (manager.canAuthenticate(AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS) return true
    // Before Android 11 canAuthenticate cannot report on device credentials; ask the keyguard.
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
        return context.getSystemService(android.app.KeyguardManager::class.java)?.isDeviceSecure == true
    }
    return false
}

private tailrec fun Context.findFragmentActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is ContextWrapper -> baseContext.findFragmentActivity()
    else -> null
}
