package com.syes.mgalery.keys.browse

import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.syes.mgalery.core.image.isVaultUri
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.core.privacy.isVaultId
import com.syes.mgalery.core.share.MAX_SHARE_COUNT
import com.syes.mgalery.core.trash.TrashActions
import com.syes.mgalery.core.trash.TrashMessage
import com.syes.mgalery.core.vault.DeleteConfirm
import com.syes.mgalery.core.vault.VaultDeleter
import com.syes.mgalery.core.vault.VaultSharePreparation
import com.syes.mgalery.core.vault.VaultSharing
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.model.TagScope
import com.syes.mgalery.domain.usecase.media.GetPrivateShareItems
import com.syes.mgalery.domain.usecase.media.ObservePrivateMedia
import com.syes.mgalery.domain.usecase.settings.ObserveAppSettings
import com.syes.mgalery.domain.usecase.settings.SetGridColumns
import com.syes.mgalery.domain.usecase.tag.ObserveTags
import com.syes.mgalery.feature.grid.TimelineItem
import com.syes.mgalery.feature.grid.toggled
import com.syes.mgalery.feature.grid.withoutHeaders
import com.syes.mgalery.keys.browse.PrivateBrowserContract.Effect
import com.syes.mgalery.keys.browse.PrivateBrowserContract.Intent
import com.syes.mgalery.keys.browse.PrivateBrowserContract.State
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

/**
 * Spec §3.5 Browse private, inclusive: "All private" = every photo with a private tag; one tag =
 * every photo carrying it, whatever its other private tags. Newest first, no date headers.
 */
@HiltViewModel
class PrivateBrowserViewModel @Inject constructor(
    observeTags: ObserveTags,
    observePrivateMedia: ObservePrivateMedia,
    observeAppSettings: ObserveAppSettings,
    private val setGridColumns: SetGridColumns,
    private val trashActions: TrashActions,
    private val vaultDeleter: VaultDeleter,
    private val getPrivateShareItems: GetPrivateShareItems,
    private val vaultSharing: VaultSharing,
) : MviViewModel<State, Intent, Effect>(State()) {

    private val selected = MutableStateFlow<Long?>(null)

    /** Whether approving the in-flight consent request ends the selection (a delete, not an Undo). */
    private var clearSelectionOnApproval = false

    @OptIn(ExperimentalCoroutinesApi::class)
    val photos: Flow<PagingData<TimelineItem>> = selected
        .flatMapLatest { tagId -> observePrivateMedia(tagId) }
        .map { it.withoutHeaders() }
        .cachedIn(viewModelScope)

    init {
        observeAppSettings()
            .map { it.gridColumns }
            .distinctUntilChanged()
            .onEach { columns -> reduce { copy(columns = columns) } }
            .launchIn(viewModelScope)
        combine(observeTags(TagScope.PRIVATE), selected) { tags, picked ->
            // A tag deleted meanwhile (Private tags tab) falls back to All private.
            val kept = picked?.takeIf { id -> tags.any { it.id == id } }
            if (kept != picked) selected.value = kept
            tags to kept
        }
            .onEach { (tags, kept) ->
                reduce { copy(tags = tags, selectedTagId = kept, loaded = true) }
            }
            .launchIn(viewModelScope)
    }

    override fun handleIntent(intent: Intent) {
        when (intent) {
            // The photos change with the chip, so a selection made under another one ends.
            is Intent.TagSelected -> {
                selected.value = intent.tagId
                reduce { copy(selection = emptySet()) }
            }

            is Intent.ColumnsChanged -> viewModelScope.launch { setGridColumns(intent.columns) }

            is Intent.PhotoClicked ->
                if (currentState.selecting) {
                    reduce { copy(selection = selection.toggled(intent.mediaId)) }
                } else {
                    emit(Effect.OpenViewer(selected.value, intent.mediaId))
                }

            is Intent.SelectionChanged -> reduce { copy(selection = intent.mediaIds) }

            Intent.ClearSelection -> reduce { copy(selection = emptySet()) }

            // Split like the grid: ordinary private pictures go to the bin (with Undo), vault items
            // are erased for good, after one confirmation that says both.
            Intent.DeleteSelected -> {
                val ids = currentState.selection
                if (ids.isEmpty()) return
                val confirm = DeleteConfirm.of(ids)
                if (confirm != null) {
                    reduce { copy(confirmDelete = confirm) }
                } else {
                    launchConsent(clearSelectionOnApproval = true) { trashActions.moveToTrash(ids) }
                }
            }

            Intent.DeleteDismissed -> reduce { copy(confirmDelete = null) }

            Intent.ShareSelected -> {
                val ids = currentState.selection
                if (ids.isEmpty()) return
                // Vault items leave Veil decrypted: the first time in a session the user is asked.
                if (vaultSharing.needsConfirmation(ids)) {
                    reduce { copy(confirmShare = true) }
                } else {
                    startShare(ids)
                }
            }

            Intent.ShareDismissed -> reduce { copy(confirmShare = false) }

            Intent.ShareConfirmed -> {
                if (!currentState.confirmShare) return
                vaultSharing.confirm()
                reduce { copy(confirmShare = false) }
                startShare(currentState.selection)
            }

            Intent.DeleteConfirmed -> confirmDelete()

            is Intent.ConsentResult -> {
                if (intent.granted && clearSelectionOnApproval) {
                    reduce { copy(selection = emptySet()) }
                }
                clearSelectionOnApproval = false
                viewModelScope.launch {
                    trashActions.onResult(intent.granted)?.let { emit(Effect.ShowMessage(it)) }
                }
            }

            is Intent.UndoTrash -> launchConsent(clearSelectionOnApproval = false) {
                trashActions.restore(intent.mediaIds)
            }
        }
    }

    /**
     * Read and cleared before suspending, so a double tap shares once. Past the cap the Route
     * refuses and says so, and the selection stays to be trimmed (no grant is made for it).
     */
    private fun startShare(ids: Set<Long>) {
        if (ids.isEmpty()) return
        val withinCap = ids.size <= MAX_SHARE_COUNT
        if (withinCap) reduce { copy(selection = emptySet()) }
        viewModelScope.launch {
            val items = getPrivateShareItems(ids)
            if (items.isEmpty()) return@launch
            if (!withinCap || items.size > MAX_SHARE_COUNT) {
                // A raw `veil-vault://` uri must never reach the intent.
                if (items.any { isVaultUri(it.uri) }) {
                    emit(Effect.ShowMessage(TrashMessage.ShareTooMany))
                } else {
                    emit(Effect.Share(items))
                }
                return@launch
            }
            when (val prepared = vaultSharing.prepare(items)) {
                is VaultSharePreparation.Ready -> emit(Effect.Share(prepared.items))

                VaultSharePreparation.Locked -> {
                    restoreSelection(ids)
                    emit(Effect.ShowMessage(TrashMessage.ShareLocked))
                }

                VaultSharePreparation.Failed -> {
                    restoreSelection(ids)
                    emit(Effect.ShowMessage(TrashMessage.ShareFailed))
                }
            }
        }
    }

    /** The share did not happen: give the selection back, unless a new one was started meanwhile. */
    private fun restoreSelection(ids: Set<Long>) {
        if (currentState.selection.isEmpty()) reduce { copy(selection = ids) }
    }

    /** Cleared first, so a double tap deletes once; vault ids leave the selection once handled. */
    private fun confirmDelete() {
        if (currentState.confirmDelete == null) return
        val ids = currentState.selection
        val vaultIds = ids.filter(::isVaultId)
        // Taken now: a selection changed while the vault part runs is not part of this delete.
        val ordinaryIds = ids.filterNot(::isVaultId)
        reduce { copy(confirmDelete = null) }
        viewModelScope.launch {
            val result = vaultDeleter.delete(vaultIds)
            result.message?.let { emit(Effect.ShowMessage(it)) }
            // A locked vault or a failed item: nothing else runs and the selection stays, to retry.
            if (!result.proceed) return@launch
            reduce { copy(selection = selection - vaultIds.toSet()) }
            if (ordinaryIds.isNotEmpty()) {
                launchConsent(clearSelectionOnApproval = true) {
                    trashActions.moveToTrash(ordinaryIds)
                }
            }
        }
    }

    private fun launchConsent(
        clearSelectionOnApproval: Boolean,
        request: suspend () -> ConsentRequest?,
    ) {
        viewModelScope.launch {
            val consent = request() ?: return@launch
            this@PrivateBrowserViewModel.clearSelectionOnApproval = clearSelectionOnApproval
            emit(Effect.LaunchConsent(consent))
        }
    }
}
