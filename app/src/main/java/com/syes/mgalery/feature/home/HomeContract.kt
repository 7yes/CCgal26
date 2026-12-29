package com.syes.mgalery.feature.home

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.core.privacy.UnlockResult
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.model.MediaAccess

object HomeContract {
    /**
     * [access] is null until the first resume. [unlocked] / [revealedCount]: Veil's lock and how
     * many private tags it shows (the top-bar lock, spec §6.4). [pendingOriginals]: encrypted
     * items whose original other apps can still read (the "Finish securing" banner).
     */
    data class State(
        val access: MediaAccess? = null,
        val permanentlyDenied: Boolean = false,
        val unlocked: Boolean = false,
        val revealedCount: Int = 0,
        val pendingOriginals: Int = 0,
    ) : UiState

    sealed interface Intent : UiIntent {
        data object Resumed : Intent
        data object GrantAccessClicked : Intent
        data class PermissionResult(val permanentlyDenied: Boolean) : Intent

        /** 🔒 / 🔓 in the top bar. */
        data object LockClicked : Intent

        data class UnlockFinished(val result: UnlockResult) : Intent

        /** "Finish securing": delete the originals of the items the vault already encrypted. */
        data object FinishSecuringClicked : Intent

        /** The system dialog's answer for the originals' deletion. */
        data class OriginalsConsentResult(val granted: Boolean) : Intent
    }

    sealed interface Effect : UiEffect {
        data object RequestPhotosPermission : Effect
        data object OpenAppSettings : Effect

        /** Show BiometricPrompt (spec §3.4, §3.6). */
        data object RequestUnlock : Effect

        data class LaunchConsent(val request: ConsentRequest) : Effect
    }
}
