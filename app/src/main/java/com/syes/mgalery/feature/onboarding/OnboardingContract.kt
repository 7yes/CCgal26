package com.syes.mgalery.feature.onboarding

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState

object OnboardingContract {
    enum class Step { PHOTOS, MEDIA_MANAGEMENT }

    data class State(
        val step: Step = Step.PHOTOS,
        val photosDenied: Boolean = false,
        val permanentlyDenied: Boolean = false,
    ) : UiState

    sealed interface Intent : UiIntent {
        data object AllowPhotosClicked : Intent

        data class PhotosPermissionResult(val permanentlyDenied: Boolean) : Intent

        data object AllowMediaManagementClicked : Intent

        data object SkipMediaManagementClicked : Intent

        /** Back from the permission dialog or a Settings screen. */
        data object Resumed : Intent
    }

    sealed interface Effect : UiEffect {
        data object RequestPhotosPermission : Effect

        data object OpenAppSettings : Effect

        data object OpenMediaManagementSettings : Effect

        data object Finished : Effect
    }
}
