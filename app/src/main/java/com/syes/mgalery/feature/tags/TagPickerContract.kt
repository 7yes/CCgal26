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
        /** Regular tags whose name contains the cleaned [query], by name. */
        val rows: List<Row> = emptyList(),
        /** False until the tag list first arrives. */
        val loaded: Boolean = false,
        /** Whether any regular tag exists (otherwise the "no tags yet" hint shows). */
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

    /** No one-off effects: every change shows in the state. */
    sealed interface Effect : UiEffect
}
