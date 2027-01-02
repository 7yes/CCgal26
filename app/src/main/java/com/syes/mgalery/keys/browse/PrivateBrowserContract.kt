package com.syes.mgalery.keys.browse

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.core.trash.TrashMessage
import com.syes.mgalery.core.vault.DeleteConfirm
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.model.ShareItem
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
        /** Selected media IDs (ordinary and vault); selection mode is on while it isn't empty. */
        val selection: Set<Long> = emptySet(),
        /**
         * Set while the user is asked to confirm a delete that includes vault items (permanent, no
         * bin, no Undo); an ordinary-only delete needs no confirmation.
         */
        val confirmDelete: DeleteConfirm? = null,
        /** Set while the once-per-session "decrypted copy" question is open. */
        val confirmShare: Boolean = false,
    ) : UiState {
        val selecting: Boolean get() = selection.isNotEmpty()
    }

    sealed interface Intent : UiIntent {
        data class TagSelected(val tagId: Long?) : Intent
        data class ColumnsChanged(val columns: Int) : Intent

        /** Opens the photo, or toggles it while selecting. */
        data class PhotoClicked(val mediaId: Long) : Intent

        /** A long press or a drag changed the selection. */
        data class SelectionChanged(val mediaIds: Set<Long>) : Intent
        data object ClearSelection : Intent
        data object DeleteSelected : Intent

        /** The confirmation of a delete that includes vault items was accepted / dismissed. */
        data object DeleteConfirmed : Intent
        data object DeleteDismissed : Intent
        data object ShareSelected : Intent

        /** The first-share-of-the-session question was accepted / dismissed. */
        data object ShareConfirmed : Intent
        data object ShareDismissed : Intent

        /** The system consent dialog (or MANAGE_MEDIA) answered. */
        data class ConsentResult(val granted: Boolean) : Intent
        data class UndoTrash(val mediaIds: List<Long>) : Intent
    }

    sealed interface Effect : UiEffect {
        /** Opens the viewer over the photos of [tagId] (null = All private). */
        data class OpenViewer(val tagId: Long?, val mediaId: Long) : Effect
        data class LaunchConsent(val request: ConsentRequest) : Effect
        data class Share(val items: List<ShareItem>) : Effect
        data class ShowMessage(val message: TrashMessage) : Effect
    }
}
