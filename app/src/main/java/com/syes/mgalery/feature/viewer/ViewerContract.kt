package com.syes.mgalery.feature.viewer

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.domain.model.MediaItem

object ViewerContract {
    /** [initialPage] is null until the opened picture's position is known. */
    data class State(val initialPage: Int? = null, val chromeVisible: Boolean = true) : UiState

    sealed interface Intent : UiIntent {
        data object ToggleChrome : Intent
        data class ToggleFavorite(val media: MediaItem) : Intent
        data class DetailsClicked(val media: MediaItem) : Intent

        /** Every picture of the album disappeared (deleted elsewhere). */
        data object ListEmptied : Intent
    }

    sealed interface Effect : UiEffect {
        data class OpenDetails(val mediaId: Long) : Effect
        data object Close : Effect
    }
}
