package com.syes.mgalery.feature.onboarding

import androidx.lifecycle.viewModelScope
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.domain.model.MediaAccess
import com.syes.mgalery.domain.usecase.access.CanManageMedia
import com.syes.mgalery.domain.usecase.access.GetMediaAccess
import com.syes.mgalery.domain.usecase.settings.CompleteOnboarding
import com.syes.mgalery.feature.onboarding.OnboardingContract.Effect
import com.syes.mgalery.feature.onboarding.OnboardingContract.Intent
import com.syes.mgalery.feature.onboarding.OnboardingContract.State
import com.syes.mgalery.feature.onboarding.OnboardingContract.Step
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.launch

@HiltViewModel
class OnboardingViewModel @Inject constructor(
    private val getMediaAccess: GetMediaAccess,
    private val canManageMedia: CanManageMedia,
    private val completeOnboarding: CompleteOnboarding,
) : MviViewModel<State, Intent, Effect>(State()) {

    private var finished = false

    override fun handleIntent(intent: Intent) {
        when (intent) {
            Intent.AllowPhotosClicked ->
                emit(
                    if (currentState.permanentlyDenied) {
                        Effect.OpenAppSettings
                    } else {
                        Effect.RequestPhotosPermission
                    },
                )

            is Intent.PhotosPermissionResult -> onPhotosResult(intent.permanentlyDenied)

            Intent.AllowMediaManagementClicked -> emit(Effect.OpenMediaManagementSettings)

            Intent.SkipMediaManagementClicked -> finish()

            Intent.Resumed -> onResumed()
        }
    }

    private fun onPhotosResult(permanentlyDenied: Boolean) {
        if (getMediaAccess() == MediaAccess.NONE) {
            reduce { copy(photosDenied = true, permanentlyDenied = permanentlyDenied) }
        } else {
            advance()
        }
    }

    private fun onResumed() {
        when (currentState.step) {
            // Back from the permission dialog or app settings with access granted.
            Step.PHOTOS -> if (getMediaAccess() != MediaAccess.NONE) advance()

            // Back from the Media management screen.
            Step.MEDIA_MANAGEMENT -> if (canManageMedia()) finish()
        }
    }

    private fun advance() {
        if (canManageMedia()) finish() else reduce { copy(step = Step.MEDIA_MANAGEMENT) }
    }

    private fun finish() {
        if (finished) return
        finished = true
        viewModelScope.launch {
            completeOnboarding()
            emit(Effect.Finished)
        }
    }
}
