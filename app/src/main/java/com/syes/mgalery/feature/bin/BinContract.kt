package com.syes.mgalery.feature.bin

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.core.trash.TrashMessage
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.policy.GridColumns

object BinContract {
    data class State(
        val columns: Int = GridColumns.DEFAULT,
        val selection: Set<Long> = emptySet(),
        /** A permanent delete waiting for the user's in-app confirmation. */
        val confirm: Confirm? = null,
    ) : UiState {
        val selecting: Boolean get() = selection.isNotEmpty()
    }

    /** Permanent deletes are confirmed in-app: with MANAGE_MEDIA the system doesn't ask. */
    sealed interface Confirm {
        data class DeleteSelected(val count: Int) : Confirm
        data object EmptyBin : Confirm
    }

    sealed interface Intent : UiIntent {
        data class ColumnsChanged(val columns: Int) : Intent

        /** Toggles the photo: the bin has no viewer. */
        data class PhotoClicked(val mediaId: Long) : Intent

        data class SelectionChanged(val mediaIds: Set<Long>) : Intent
        data object ClearSelection : Intent
        data object RestoreSelected : Intent
        data object RestoreAll : Intent
        data object DeleteSelected : Intent
        data object EmptyBin : Intent
        data object Confirmed : Intent
        data object ConfirmDismissed : Intent
        data class ConsentResult(val granted: Boolean) : Intent
    }

    sealed interface Effect : UiEffect {
        data class LaunchConsent(val request: ConsentRequest) : Effect
        data class ShowMessage(val message: TrashMessage) : Effect
    }
}
