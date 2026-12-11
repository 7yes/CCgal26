package com.syes.mgalery.core.privacy

import androidx.biometric.BiometricPrompt
import org.junit.Assert.assertEquals
import org.junit.Test

class UnlockErrorTest {

    @Test
    fun `dismissals are silent`() {
        listOf(
            BiometricPrompt.ERROR_USER_CANCELED,
            BiometricPrompt.ERROR_NEGATIVE_BUTTON,
            BiometricPrompt.ERROR_CANCELED,
        ).forEach { code ->
            assertEquals(UnlockResult.Cancelled, unlockError(code, "Cancelled"))
        }
    }

    @Test
    fun `lockout and other errors show the system message`() {
        assertEquals(
            UnlockResult.Failed("Too many attempts. Try again later."),
            unlockError(BiometricPrompt.ERROR_LOCKOUT, "Too many attempts. Try again later."),
        )
        assertEquals(
            UnlockResult.Failed("No PIN"),
            unlockError(BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL, "No PIN"),
        )
    }
}
