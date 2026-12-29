package com.syes.mgalery.feature.details

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.domain.model.GeoPoint
import com.syes.mgalery.domain.model.MediaDetails
import com.syes.mgalery.domain.model.Tag

object DetailsContract {
    /**
     * [tags] are live: in Veil the regular tags and revealed private ones, in Veil Keys all of
     * them. [hidden]: Veil must not show this picture now (a stale sheet after a lock); null until
     * Veil knows, and the sheet shows nothing but loading until then. Always false in Veil Keys.
     */
    data class State(
        val loading: Boolean = true,
        val details: MediaDetails? = null,
        val tags: List<Tag> = emptyList(),
        val hidden: Boolean? = false,
        /** The item lives in the encrypted vault (negative id): its details come from the blob. */
        val storedEncrypted: Boolean = false,
    ) : UiState

    sealed interface Intent : UiIntent {
        data object OpenInMapsClicked : Intent
    }

    sealed interface Effect : UiEffect {
        data class OpenMap(val point: GeoPoint) : Effect
    }
}
