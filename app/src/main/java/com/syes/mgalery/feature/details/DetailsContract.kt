package com.syes.mgalery.feature.details

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.domain.model.GeoPoint
import com.syes.mgalery.domain.model.MediaDetails
import com.syes.mgalery.domain.model.Tag

object DetailsContract {
    /** [tags] are live: the regular tags on the picture (M4 adds revealed private ones). */
    data class State(
        val loading: Boolean = true,
        val details: MediaDetails? = null,
        val tags: List<Tag> = emptyList(),
    ) : UiState

    sealed interface Intent : UiIntent {
        data object OpenInMapsClicked : Intent
    }

    sealed interface Effect : UiEffect {
        data class OpenMap(val point: GeoPoint) : Effect
    }
}
