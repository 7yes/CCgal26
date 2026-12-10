package com.syes.mgalery.feature.grid

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.domain.policy.GridColumns

object GridContract {
    data class State(val columns: Int = GridColumns.DEFAULT) : UiState

    sealed interface Intent : UiIntent {
        data class ColumnsChanged(val columns: Int) : Intent
        data class PhotoClicked(val mediaId: Long) : Intent
        data object Resumed : Intent
    }

    sealed interface Effect : UiEffect {
        data class OpenViewer(val mediaId: Long) : Effect

        /** The day changed since the date headers were built (Today / Yesterday are stale). */
        data object RefreshPhotos : Effect
    }
}
