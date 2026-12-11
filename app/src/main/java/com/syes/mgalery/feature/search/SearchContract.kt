package com.syes.mgalery.feature.search

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.policy.GridColumns

object SearchContract {
    data class State(
        val columns: Int = GridColumns.DEFAULT,
        val query: String = "",
        /** Selected tags first, then the ones whose name contains the cleaned [query]. */
        val chips: List<Tag> = emptyList(),
        val selected: Set<Long> = emptySet(),
        /** False until the tag list first arrives. */
        val loaded: Boolean = false,
        /** Whether any regular tag exists (otherwise the "no tags yet" state shows). */
        val hasTags: Boolean = false,
    ) : UiState

    sealed interface Intent : UiIntent {
        data class QueryChanged(val query: String) : Intent
        data class TagToggled(val tagId: Long) : Intent
        data class ColumnsChanged(val columns: Int) : Intent
        data class PhotoClicked(val mediaId: Long) : Intent
    }

    sealed interface Effect : UiEffect {
        /** Opens the viewer over the current results; [tagIds] sorted, so the key is stable. */
        data class OpenViewer(val tagIds: List<Long>, val mediaId: Long) : Effect
    }
}
