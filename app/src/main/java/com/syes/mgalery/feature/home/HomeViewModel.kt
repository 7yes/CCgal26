package com.syes.mgalery.feature.home

import androidx.lifecycle.viewModelScope
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.core.privacy.DeviceSecurity
import com.syes.mgalery.core.privacy.UnlockResult
import com.syes.mgalery.core.ui.AppMessage
import com.syes.mgalery.core.ui.AppMessages
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.domain.model.MediaAccess
import com.syes.mgalery.domain.usecase.access.GetMediaAccess
import com.syes.mgalery.domain.usecase.media.SyncMedia
import com.syes.mgalery.domain.usecase.privacy.GetLockCount
import com.syes.mgalery.domain.usecase.privacy.LockVeil
import com.syes.mgalery.domain.usecase.privacy.ObserveLockState
import com.syes.mgalery.domain.usecase.privacy.ObserveRevealedTags
import com.syes.mgalery.domain.usecase.privacy.UnlockVeil
import com.syes.mgalery.domain.usecase.vault.CompleteVaultOriginalsDelete
import com.syes.mgalery.domain.usecase.vault.RequestVaultOriginalsDelete
import com.syes.mgalery.domain.usecase.vault.SecureVanishedVaultOriginals
import com.syes.mgalery.domain.usecase.vault.VaultCoordinator
import com.syes.mgalery.feature.home.HomeContract.Effect
import com.syes.mgalery.feature.home.HomeContract.Intent
import com.syes.mgalery.feature.home.HomeContract.State
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val getMediaAccess: GetMediaAccess,
    private val syncMedia: SyncMedia,
    observeLockState: ObserveLockState,
    private val observeRevealedTags: ObserveRevealedTags,
    private val unlockVeil: UnlockVeil,
    private val lockVeil: LockVeil,
    private val deviceSecurity: DeviceSecurity,
    private val appMessages: AppMessages,
    private val getLockCount: GetLockCount,
    private val vault: VaultCoordinator,
    private val requestVaultOriginalsDelete: RequestVaultOriginalsDelete,
    private val completeVaultOriginalsDelete: CompleteVaultOriginalsDelete,
    private val secureVanishedVaultOriginals: SecureVanishedVaultOriginals,
) : MviViewModel<State, Intent, Effect>(State()) {

    private val lockState = observeLockState()

    /**
     * The lock count when the unlock prompt was asked for; null when none was. Any lock since
     * (e.g. leaving the app with the prompt up) makes the request stale.
     */
    private var unlockRequest: Long? = null

    private val unlockInFlight: Boolean
        get() = unlockRequest == getLockCount()

    /**
     * Whether a 🔒 tap is ignored because the prompt may still be up. Cleared on resume too: a
     * result lost to a rotation must not leave the button dead. Resuming doesn't make the request
     * stale, so a result arriving after it still counts (only a lock does).
     */
    private var promptPending = false

    init {
        // Read it now: Home is only RESUMED after its enter transition, and must not fade in blank.
        refreshAccess()
        combine(lockState, observeRevealedTags()) { lock, revealed ->
            (lock == LockState.UNLOCKED) to revealed.size
        }
            .onEach { (unlocked, count) ->
                reduce { copy(unlocked = unlocked, revealedCount = count) }
            }
            .launchIn(viewModelScope)
        vault.status
            .onEach { status ->
                reduce {
                    copy(
                        pendingOriginals = status.awaitingOriginalDelete,
                        securing = status.securing,
                        restoring = status.restoring,
                        locationWaiting = status.needsLocationAccess,
                        stalledRestores = status.stalledRestores,
                    )
                }
            }
            .launchIn(viewModelScope)
        // Originals that vanished meanwhile need no consent: the banner count drops without a tap.
        viewModelScope.launch {
            try {
                secureVanishedVaultOriginals()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Only a convenience: the next tap or start tries again.
            }
        }
    }

    override fun handleIntent(intent: Intent) {
        when (intent) {
            Intent.Resumed -> {
                promptPending = false
                refreshAccess()
                // The permission may have been granted in Settings meanwhile: the waiting moves
                // run now (a no-op when a worker is already running or none is pending).
                if (currentState.locationWaiting > 0) {
                    viewModelScope.launch { vault.locationAccessGranted() }
                }
            }

            Intent.GrantAccessClicked ->
                emit(
                    if (currentState.permanentlyDenied) {
                        Effect.OpenAppSettings
                    } else {
                        Effect.RequestPhotosPermission
                    },
                )

            is Intent.PermissionResult -> onPermissionResult(intent.permanentlyDenied)

            Intent.LockClicked -> when {
                lockState.value == LockState.UNLOCKED -> lockVeil()

                // The prompt is already up: no second one.
                promptPending && unlockInFlight -> Unit

                // Spec §7: private features need a secure lock screen.
                !deviceSecurity.canUnlock() -> appMessages.post(AppMessage.NoScreenLock)

                else -> {
                    unlockRequest = getLockCount()
                    promptPending = true
                    emit(Effect.RequestUnlock)
                }
            }

            is Intent.UnlockFinished -> onUnlockFinished(intent.result)

            Intent.FinishSecuringClicked -> finishSecuring()

            is Intent.OriginalsConsentResult -> onOriginalsConsentResult(intent.granted)

            Intent.AllowLocationClicked -> emit(
                if (currentState.locationBlocked) {
                    Effect.OpenAppSettings
                } else {
                    Effect.RequestLocationPermission
                },
            )

            is Intent.LocationPermissionResult -> {
                reduce { copy(locationBlocked = !intent.granted && intent.blocked) }
                // The queued moves run again right away.
                if (intent.granted) viewModelScope.launch { vault.locationAccessGranted() }
            }

            is Intent.LocationPermissionChecked ->
                reduce { copy(locationBlocked = !intent.granted && intent.blocked) }

            Intent.RetryRestoresClicked -> viewModelScope.launch { vault.retryStalledRestores() }
        }
    }

    /** The originals' request whose system dialog is up; one at a time, never launched by itself. */
    private var originalsInFlight: ConsentRequest? = null
    private var originalsRequesting = false

    private fun finishSecuring() {
        if (originalsRequesting || originalsInFlight != null) return
        originalsRequesting = true
        viewModelScope.launch {
            try {
                val request = requestVaultOriginalsDelete()
                if (request == null) {
                    // Never a silent no-op: say why nothing happened.
                    appMessages.post(AppMessage.NothingToFinish)
                    return@launch
                }
                originalsInFlight = request
                emit(Effect.LaunchConsent(request))
            } finally {
                originalsRequesting = false
            }
        }
    }

    private fun onOriginalsConsentResult(granted: Boolean) {
        val request = originalsInFlight ?: return
        originalsInFlight = null
        viewModelScope.launch {
            // Denied: nothing changes and the banner stays; the user can try again. Approved: the
            // overview drops the secured ones; any MediaStore kept stay on the banner.
            completeVaultOriginalsDelete(request, granted)
            if (!granted) appMessages.post(AppMessage.Cancelled)
            // An item whose restore waited behind this dialog is decided now.
            vault.reconcile()
        }
    }

    private fun onUnlockFinished(result: UnlockResult) {
        val live = unlockInFlight
        unlockRequest = null
        promptPending = false
        when (result) {
            UnlockResult.Success -> {
                // A late result (Veil locked since the request) or one never asked for.
                if (!live) return
                unlockVeil()
                viewModelScope.launch {
                    if (observeRevealedTags.current().isEmpty()) {
                        appMessages.post(AppMessage.NothingRevealed)
                    }
                }
            }

            UnlockResult.Cancelled -> Unit

            // Lockout or another error: the system's message, and nothing is revealed.
            is UnlockResult.Failed -> appMessages.post(AppMessage.UnlockFailed(result.message))
        }
    }

    /**
     * The dialog or "Select photos" picker may change the selection without changing the level.
     * [permanentlyDenied] also covers a PARTIAL grant whose missing media permission is blocked
     * (the banner then opens settings); with FULL access nothing is blocked.
     */
    private fun onPermissionResult(permanentlyDenied: Boolean) {
        val access = getMediaAccess()
        reduce {
            copy(
                access = access,
                permanentlyDenied = permanentlyDenied && access != MediaAccess.FULL,
            )
        }
        if (access != MediaAccess.NONE) viewModelScope.launch { syncMedia() }
    }

    /**
     * Access changes outside the app (Settings, the partial picker): re-read it and re-sync when
     * it changed.
     */
    private fun refreshAccess() {
        val access = getMediaAccess()
        if (access == currentState.access) return
        reduce {
            copy(
                access = access,
                permanentlyDenied = permanentlyDenied && access == MediaAccess.NONE,
            )
        }
        if (access != MediaAccess.NONE) viewModelScope.launch { syncMedia() }
    }
}
