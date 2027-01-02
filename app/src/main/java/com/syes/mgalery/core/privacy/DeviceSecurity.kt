package com.syes.mgalery.core.privacy

import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** Spec §3.6: a strong biometric (fingerprint) first, the device PIN / pattern as fallback. */
const val UNLOCK_AUTHENTICATORS = BIOMETRIC_STRONG or DEVICE_CREDENTIAL

/** Spec §3.4, §7: without a secure lock screen private features stay off. */
fun interface DeviceSecurity {
    fun canUnlock(): Boolean
}

class BiometricDeviceSecurity @Inject constructor(
    @ApplicationContext private val context: Context,
) : DeviceSecurity {
    override fun canUnlock(): Boolean =
        BiometricManager.from(context).canAuthenticate(UNLOCK_AUTHENTICATORS) ==
            BiometricManager.BIOMETRIC_SUCCESS
}
