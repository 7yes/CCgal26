package com.syes.mgalery.feature.viewer

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.core.trash.TrashMessage
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.domain.model.ShareItem

object ViewerContract {
    /**
     * [initialPage] is null until the opened picture's position is known. [confirmDeleteId] is the
     * vault item the user is being asked to delete for good (permanent, no bin, no Undo).
     */
    data class State(
        val initialPage: Int? = null,
        val chromeVisible: Boolean = true,
        val confirmDeleteId: Long? = null,
        /** The vault item waiting for the once-per-session "decrypted copy" question to be answered. */
        val confirmShare: ShareItem? = null,
    ) : UiState

    sealed interface Intent : UiIntent {
        data object ToggleChrome : Intent
        data class ToggleFavorite(val media: MediaItem) : Intent
        data class ShareClicked(val media: MediaItem) : Intent
        data class TagsClicked(val media: MediaItem) : Intent
        data class DetailsClicked(val media: MediaItem) : Intent
        data class DeleteClicked(val media: MediaItem) : Intent

        /** The confirmation of a vault item's permanent deletion was accepted / dismissed. */
        data object VaultDeleteConfirmed : Intent
        data object VaultDeleteDismissed : Intent

        /** The first-share-of-the-session question was accepted / dismissed. */
        data object VaultShareConfirmed : Intent
        data object VaultShareDismissed : Intent

        /** The system consent dialog (or MANAGE_MEDIA) answered. */
        data class ConsentResult(val granted: Boolean) : Intent

        data class UndoTrash(val mediaIds: List<Long>) : Intent

        /** Every picture of the album disappeared (deleted elsewhere). */
        data object ListEmptied : Intent
    }

    sealed interface Effect : UiEffect {
        data class OpenDetails(val mediaId: Long) : Effect
        data class OpenTags(val mediaId: Long) : Effect
        data class Share(val items: List<ShareItem>) : Effect
        data class LaunchConsent(val request: ConsentRequest) : Effect
        data class ShowMessage(val message: TrashMessage) : Effect
        data object Close : Effect
    }
}
