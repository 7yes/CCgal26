package com.syes.mgalery.keys.browse

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.policy.GridColumns

object PrivateBrowserContract {
    data class State(
        val columns: Int = GridColumns.DEFAULT,
        /** Private tags by name: the chips after "All private". */
        val tags: List<Tag> = emptyList(),
        /** null = All private. */
        val selectedTagId: Long? = null,
        /** False until the tag list first arrives. */
        val loaded: Boolean = false,
    ) : UiState

    sealed interface Intent : UiIntent {
        data class TagSelected(val tagId: Long?) : Intent
        data class ColumnsChanged(val columns: Int) : Intent
        data class PhotoClicked(val mediaId: Long) : Intent
    }

    sealed interface Effect : UiEffect {
        /** Opens the viewer over the photos of [tagId] (null = All private). */
        data class OpenViewer(val tagId: Long?, val mediaId: Long) : Effect
    }
}
