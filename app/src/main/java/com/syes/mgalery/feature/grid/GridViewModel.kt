package com.syes.mgalery.feature.grid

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
import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.usecase.media.FilterVisible
import com.syes.mgalery.domain.usecase.media.GetShareItems
import com.syes.mgalery.domain.usecase.media.ObservePagedMedia
import com.syes.mgalery.domain.usecase.media.ToggleFavorite
import com.syes.mgalery.domain.usecase.privacy.ObserveLockState
import com.syes.mgalery.domain.usecase.settings.ObserveAppSettings
import com.syes.mgalery.domain.usecase.settings.SetGridColumns
import com.syes.mgalery.feature.grid.GridContract.Effect
import com.syes.mgalery.feature.grid.GridContract.Intent
import com.syes.mgalery.feature.grid.GridContract.State
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Clock
import java.time.LocalDate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

@HiltViewModel(assistedFactory = GridViewModel.Factory::class)
class GridViewModel @AssistedInject constructor(
    @Assisted filter: MediaFilter,
    observePagedMedia: ObservePagedMedia,
    observeAppSettings: ObserveAppSettings,
    private val setGridColumns: SetGridColumns,
    private val toggleFavorite: ToggleFavorite,
    private val getShareItems: GetShareItems,
    private val trashActions: TrashActions,
    private val vaultDeleter: VaultDeleter,
    private val vaultSharing: VaultSharing,
    private val clock: Clock,
    private val observeLockState: ObserveLockState,
    private val filterVisible: FilterVisible,
) : MviViewModel<State, Intent, Effect>(State()) {

    /** The day the current date headers were built for. */
    @Volatile
    private var headersDate: LocalDate = LocalDate.now(clock)

    /**
     * Whether approving the in-flight consent request ends the selection: true for a delete, false
     * for an Undo (the user may have started a new, unrelated selection since).
     */
    private var clearSelectionOnApproval = false

    @OptIn(ExperimentalCoroutinesApi::class)
    val photos: Flow<PagingData<TimelineItem>> = state
        .map { it.type }
        .distinctUntilChanged()
        .flatMapLatest { type -> observePagedMedia(filter, type = type) }
        .map { page ->
            val today = LocalDate.now(clock)
            headersDate = today
            page.withDateHeaders(today, clock.zone)
        }
        .cachedIn(viewModelScope)

    init {
        observeAppSettings()
            .map { it.gridColumns }
            .distinctUntilChanged()
            .onEach { columns -> reduce { copy(columns = columns) } }
            .launchIn(viewModelScope)
        // A selection made while unlocked may hold private photos: it must not outlive the lock,
        // nor may a delete consent approved afterwards end a selection made since.
        observeLockState()
            .filter { it == LockState.LOCKED }
            .onEach {
                clearSelectionOnApproval = false
                clearSelection()
                reduce { copy(confirmDelete = null, confirmShare = false) }
            }
            .launchIn(viewModelScope)
    }

    override fun handleIntent(intent: Intent) {
        when (intent) {
            is Intent.ColumnsChanged -> viewModelScope.launch { setGridColumns(intent.columns) }

            // Selected photos of another type would vanish from the grid, so the selection ends.
            is Intent.TypeSelected -> reduce { copy(type = intent.type, selection = emptySet()) }

            is Intent.PhotoClicked ->
                if (currentState.selecting) {
                    reduce { copy(selection = selection.toggled(intent.mediaId)) }
                } else {
                    emit(Effect.OpenViewer(intent.mediaId, currentState.type))
                }

            is Intent.SelectionChanged -> reduce { copy(selection = intent.mediaIds) }

            Intent.ClearSelection -> clearSelection()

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

            Intent.TagSelected -> {
                // The sheet applies every tap at once, so there's nothing to come back to: the
                // selection ends here, like after Share and Favorite (read and cleared first, so a
                // double tap opens one sheet).
                val ids = currentState.selection
                if (ids.isEmpty()) return
                clearSelection()
                viewModelScope.launch {
                    val visible = filterVisible(ids)
                    if (visible.isNotEmpty()) emit(Effect.OpenTagPicker(visible))
                }
            }

            Intent.FavoriteSelected -> {
                // Read and cleared before suspending, so a double tap toggles once.
                val ids = currentState.selection
                if (ids.isEmpty()) return
                clearSelection()
                viewModelScope.launch { toggleFavorite(filterVisible(ids)) }
            }

            // A selection holding vault items is split: the ordinary ones go to the bin (with Undo),
            // the vault ones are erased for good. One dialog says both and nothing runs before it
            // is confirmed (Task 18).
            Intent.DeleteSelected -> {
                val confirm = DeleteConfirm.of(currentState.selection)
                if (confirm != null) {
                    reduce { copy(confirmDelete = confirm) }
                } else {
                    launchConsent(clearSelectionOnApproval = true) {
                        val ids = filterVisible(currentState.selection)
                        if (ids.isEmpty()) null else trashActions.moveToTrash(ids)
                    }
                }
            }

            Intent.DeleteDismissed -> reduce { copy(confirmDelete = null) }

            Intent.DeleteConfirmed -> confirmDelete()

            is Intent.ConsentResult -> {
                // Approved delete: the photos are already gone from MediaStore. A declined request
                // keeps the selection, so the user can try again.
                if (intent.granted && clearSelectionOnApproval) clearSelection()
                clearSelectionOnApproval = false
                viewModelScope.launch {
                    trashActions.onResult(intent.granted)?.let { emit(Effect.ShowMessage(it)) }
                }
            }

            is Intent.UndoTrash -> launchConsent(clearSelectionOnApproval = false) {
                trashActions.restore(intent.mediaIds)
            }

            // The app may have sat in the background past midnight.
            Intent.Resumed -> if (LocalDate.now(clock) != headersDate) emit(Effect.RefreshPhotos)
        }
    }

    private fun clearSelection() = reduce { copy(selection = emptySet()) }

    /**
     * [ids] is read and cleared before suspending, so a double tap shares once. Past the cap the
     * Route refuses to share and says so: the selection stays, to be trimmed (and no grant is made
     * for a share that cannot happen). GetShareItems already keeps only visible items (the same
     * rule as FilterVisible); vault items get their share-provider URI at this moment.
     */
    private fun startShare(ids: Set<Long>) {
        if (ids.isEmpty()) return
        val withinCap = ids.size <= MAX_SHARE_COUNT
        if (withinCap) clearSelection()
        viewModelScope.launch {
            val items = getShareItems(ids)
            if (items.isEmpty()) return@launch
            if (!withinCap || items.size > MAX_SHARE_COUNT) {
                // A raw `veil-vault://` uri must never reach the intent: with vault items the
                // message replaces the share; ordinary items still go to the Route, which says it.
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
                    // Not restored while Veil is locked: a selection must not outlive the lock.
                    if (observeLockState().value != LockState.LOCKED) restoreSelection(ids)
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

    /**
     * The user confirmed. Cleared first, so a double tap deletes once. The vault ids leave the
     * selection once handled; the ordinary ones then go through the bin's consent round trip, which
     * ends the selection when approved (a declined request keeps it, to try again).
     */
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
                    val ordinary = filterVisible(ordinaryIds)
                    if (ordinary.isEmpty()) null else trashActions.moveToTrash(ordinary)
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
            this@GridViewModel.clearSelectionOnApproval = clearSelectionOnApproval
            emit(Effect.LaunchConsent(consent))
        }
    }

    @AssistedFactory
    interface Factory {
        fun create(filter: MediaFilter): GridViewModel
    }
}
