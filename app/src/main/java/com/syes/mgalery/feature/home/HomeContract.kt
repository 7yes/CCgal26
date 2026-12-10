package com.syes.mgalery.feature.home

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.domain.model.MediaAccess

object HomeContract {
    /** [access] is null until the first resume. */
    data class State(val access: MediaAccess? = null, val permanentlyDenied: Boolean = false) :
        UiState

    sealed interface Intent : UiIntent {
        data object Resumed : Intent
        data object GrantAccessClicked : Intent
        data class PermissionResult(val permanentlyDenied: Boolean) : Intent
    }

    sealed interface Effect : UiEffect {
        data object RequestPhotosPermission : Effect
        data object OpenAppSettings : Effect
    }
}
