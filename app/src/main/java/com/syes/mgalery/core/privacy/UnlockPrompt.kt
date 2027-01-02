package com.syes.mgalery.core.privacy

import androidx.activity.compose.LocalActivity
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

sealed interface UnlockResult {
    data object Success : UnlockResult

    /** Dismissed by the user or the system (e.g. the app left): nothing to say. */
    data object Cancelled : UnlockResult

    /** Lockout or another error; [message] is the system's own text (spec §3.6, §7). */
    data class Failed(val message: String) : UnlockResult
}

/** What a BiometricPrompt error means for the user. */
fun unlockError(errorCode: Int, message: CharSequence): UnlockResult = when (errorCode) {
    BiometricPrompt.ERROR_USER_CANCELED,
    BiometricPrompt.ERROR_NEGATIVE_BUTTON,
    BiometricPrompt.ERROR_CANCELED,
    -> UnlockResult.Cancelled

    else -> UnlockResult.Failed(message.toString())
}

/**
 * Shows BiometricPrompt over this activity (strong biometric or device credential). Built per
 * request: a result lost to a rotation just leaves the app locked. A non-matching finger keeps the
 * prompt open (`onAuthenticationFailed` is not an outcome).
 */
fun FragmentActivity.showUnlockPrompt(title: String, onResult: (UnlockResult) -> Unit) {
    val callback = object : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
            onResult(UnlockResult.Success)
        }

        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
            onResult(unlockError(errorCode, errString))
        }
    }
    val info = BiometricPrompt.PromptInfo.Builder()
        .setTitle(title)
        .setAllowedAuthenticators(UNLOCK_AUTHENTICATORS)
        .build()
    BiometricPrompt(this, ContextCompat.getMainExecutor(this), callback).authenticate(info)
}

/** A launcher for [showUnlockPrompt] on the current (Fragment)activity. */
@Composable
fun rememberUnlockPrompt(title: String, onResult: (UnlockResult) -> Unit): () -> Unit {
    val activity = LocalActivity.current as? FragmentActivity
    val currentOnResult by rememberUpdatedState(onResult)
    return remember(activity, title) {
        { activity?.showUnlockPrompt(title) { currentOnResult(it) } }
    }
}
