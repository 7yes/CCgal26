package com.syes.mgalery.feature.grid

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.core.trash.TrashMessage
import com.syes.mgalery.core.vault.DeleteConfirm
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.model.MediaTypeFilter
import com.syes.mgalery.domain.model.ShareItem
import com.syes.mgalery.domain.policy.GridColumns

object GridContract {
    data class State(
        val columns: Int = GridColumns.DEFAULT,
        /** Selected media IDs; selection mode is on while it isn't empty. */
        val selection: Set<Long> = emptySet(),
        /** The All / Photos / Videos chip; kept in memory only (not persisted). */
        val type: MediaTypeFilter = MediaTypeFilter.All,
        /**
         * Set while the user is asked to confirm a delete that includes vault items (permanent, no
         * bin, no Undo); an ordinary-only delete needs no confirmation.
         */
        val confirmDelete: DeleteConfirm? = null,
        /**
         * Set while the user is asked, once per session, whether vault items may leave Veil through
         * the Sharesheet as a decrypted copy.
         */
        val confirmShare: Boolean = false,
    ) : UiState {
        val selecting: Boolean get() = selection.isNotEmpty()
    }

    sealed interface Intent : UiIntent {
        data class ColumnsChanged(val columns: Int) : Intent

        /** A type chip was picked; the grid re-queries and any selection ends. */
        data class TypeSelected(val type: MediaTypeFilter) : Intent

        /** Opens the photo, or toggles it while selecting. */
        data class PhotoClicked(val mediaId: Long) : Intent

        /** A long press or a drag changed the selection. */
        data class SelectionChanged(val mediaIds: Set<Long>) : Intent

        data object ClearSelection : Intent
        data object ShareSelected : Intent
        data object TagSelected : Intent
        data object FavoriteSelected : Intent
        data object DeleteSelected : Intent

        /** The confirmation of a delete that includes vault items was accepted / dismissed. */
        data object DeleteConfirmed : Intent
        data object DeleteDismissed : Intent

        /** The first-share-of-the-session question was accepted / dismissed. */
        data object ShareConfirmed : Intent
        data object ShareDismissed : Intent

        /** The system consent dialog (or MANAGE_MEDIA) answered. */
        data class ConsentResult(val granted: Boolean) : Intent

        data class UndoTrash(val mediaIds: List<Long>) : Intent
        data object Resumed : Intent
    }

    sealed interface Effect : UiEffect {
        /** The viewer pages through the same list the grid shows, so it gets the [type] too. */
        data class OpenViewer(val mediaId: Long, val type: MediaTypeFilter) : Effect

        /** The day changed since the date headers were built (Today / Yesterday are stale). */
        data object RefreshPhotos : Effect

        data class Share(val items: List<ShareItem>) : Effect
        data class OpenTagPicker(val mediaIds: List<Long>) : Effect
        data class LaunchConsent(val request: ConsentRequest) : Effect
        data class ShowMessage(val message: TrashMessage) : Effect
    }
}
