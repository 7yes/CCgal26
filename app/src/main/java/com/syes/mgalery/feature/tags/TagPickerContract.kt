package com.syes.mgalery.feature.tags

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.model.TagCheck
import com.syes.mgalery.domain.model.TagNameError

object TagPickerContract {
    /** A listed tag and whether all, some or none of the photos carry it. */
    data class Row(val tag: Tag, val check: TagCheck)

    data class State(
        val mediaCount: Int,
        val query: String = "",
        /** Listed tags containing the cleaned [query], by name (see the ViewModel for private ones). */
        val rows: List<Row> = emptyList(),
        /** False until the tag list first arrives. */
        val loaded: Boolean = false,
        /** Whether any tag is listed at all (otherwise the "no tags yet" hint shows). */
        val hasTags: Boolean = false,
        /** The cleaned [query] when no listed tag has that name: offered as "Create …". */
        val newName: String? = null,
        /** Why the last create was refused; cleared when the text changes. */
        val error: TagNameError? = null,
    ) : UiState

    sealed interface Intent : UiIntent {
        data class QueryChanged(val query: String) : Intent

        /** Carries the row as shown, so the tap acts on what the user saw. */
        data class TagClicked(val row: Row) : Intent

        data object CreateClicked : Intent
    }

    sealed interface Effect : UiEffect {
        /** The photos just got a private tag Veil doesn't show: they're gone, so is the sheet. */
        data object Close : Effect
    }
}
