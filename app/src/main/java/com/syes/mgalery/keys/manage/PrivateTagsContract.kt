package com.syes.mgalery.keys.manage

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.model.TagNameError
import com.syes.mgalery.domain.model.TagWithCount

object PrivateTagsContract {
    /** [dialog] lives in the state, so it survives rotation. */
    data class State(
        val loaded: Boolean = false,
        val tags: List<TagWithCount> = emptyList(),
        val dialog: Dialog? = null,
    ) : UiState

    sealed interface Dialog {
        data class Create(val name: String = "", val error: TagNameError? = null) : Dialog

        data class Rename(val tag: Tag, val name: String, val error: TagNameError? = null) :
            Dialog

        /**
         * [restoredFromVault]: encrypted items that lose their last private tag and leave the
         * vault; null while it loads (Delete stays disabled until the user can see it).
         */
        data class Delete(val tag: Tag, val count: Int, val restoredFromVault: Int? = null) :
            Dialog
    }

    sealed interface Intent : UiIntent {
        data object CreateClicked : Intent
        data class RenameClicked(val tag: Tag) : Intent
        data class NameChanged(val name: String) : Intent

        /** Save in the Create or Rename dialog. */
        data object NameConfirmed : Intent

        data class DeleteClicked(val item: TagWithCount) : Intent
        data object DeleteConfirmed : Intent
        data object DialogDismissed : Intent
    }

    /** No one-off effects: every change shows in the state. */
    sealed interface Effect : UiEffect
}
