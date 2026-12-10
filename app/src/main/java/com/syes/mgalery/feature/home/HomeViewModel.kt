package com.syes.mgalery.feature.home

import androidx.lifecycle.viewModelScope
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.domain.model.MediaAccess
import com.syes.mgalery.domain.usecase.access.GetMediaAccess
import com.syes.mgalery.domain.usecase.media.SyncMedia
import com.syes.mgalery.feature.home.HomeContract.Effect
import com.syes.mgalery.feature.home.HomeContract.Intent
import com.syes.mgalery.feature.home.HomeContract.State
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.launch

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val getMediaAccess: GetMediaAccess,
    private val syncMedia: SyncMedia,
) : MviViewModel<State, Intent, Effect>(State()) {

    init {
        // Read it now: Home is only RESUMED after its enter transition, and must not fade in blank.
        refreshAccess()
    }

    override fun handleIntent(intent: Intent) {
        when (intent) {
            Intent.Resumed -> refreshAccess()

            Intent.GrantAccessClicked ->
                emit(
                    if (currentState.permanentlyDenied) {
                        Effect.OpenAppSettings
                    } else {
                        Effect.RequestPhotosPermission
                    },
                )

            is Intent.PermissionResult -> onPermissionResult(intent.permanentlyDenied)
        }
    }

    /** The dialog or "Select photos" picker may change the selection without changing the level. */
    private fun onPermissionResult(permanentlyDenied: Boolean) {
        val access = getMediaAccess()
        reduce {
            copy(
                access = access,
                permanentlyDenied =
                    permanentlyDenied && access == MediaAccess.NONE,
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
