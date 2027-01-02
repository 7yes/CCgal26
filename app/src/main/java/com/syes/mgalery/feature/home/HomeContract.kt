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
     *
     * The vault's progress: [securing] / [restoring] are moves running now; [locationWaiting] are
     * private items that wait for the photo-location permission (the prompt shows while it is
     * above zero, [locationBlocked] once the system will not ask again, so the action opens
     * settings); [stalledRestores] could not be brought back out of the vault after every
     * attempt and wait for the user's retry.
     */
    data class State(
        val access: MediaAccess? = null,
        val permanentlyDenied: Boolean = false,
        val unlocked: Boolean = false,
        val revealedCount: Int = 0,
        val pendingOriginals: Int = 0,
        val securing: Int = 0,
        val restoring: Int = 0,
        val locationWaiting: Int = 0,
        val locationBlocked: Boolean = false,
        val stalledRestores: Int = 0,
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

        /** "Allow" on the location prompt: asks for ACCESS_MEDIA_LOCATION (or opens settings). */
        data object AllowLocationClicked : Intent

        /** The answer to that request; [blocked] when the system will not show the dialog again. */
        data class LocationPermissionResult(val granted: Boolean, val blocked: Boolean) : Intent

        /**
         * The permission's real state, read on every resume (the user may have changed it in
         * Settings): a grant clears [State.locationBlocked].
         */
        data class LocationPermissionChecked(val granted: Boolean, val blocked: Boolean) : Intent

        /** "Try again" on the stalled-restores banner: the user's explicit retry. */
        data object RetryRestoresClicked : Intent
    }

    sealed interface Effect : UiEffect {
        data object RequestPhotosPermission : Effect
        data object OpenAppSettings : Effect

        /** Show BiometricPrompt (spec §3.4, §3.6). */
        data object RequestUnlock : Effect

        data class LaunchConsent(val request: ConsentRequest) : Effect

        /** The system dialog for ACCESS_MEDIA_LOCATION. */
        data object RequestLocationPermission : Effect
    }
}
