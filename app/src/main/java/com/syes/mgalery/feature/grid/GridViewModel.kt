package com.syes.mgalery.feature.grid

import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.core.privacy.isVaultId
import com.syes.mgalery.core.share.MAX_SHARE_COUNT
import com.syes.mgalery.core.trash.TrashActions
import com.syes.mgalery.core.trash.TrashMessage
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
    private val clock: Clock,
    observeLockState: ObserveLockState,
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
                // Read and cleared before suspending, so a double tap shares once.
                val ids = currentState.selection
                if (ids.isEmpty()) return
                // Vault items are shared through plan Task 19; until then nothing reaches MediaStore.
                if (ids.any(::isVaultId)) {
                    emit(Effect.ShowMessage(TrashMessage.NotAvailableForPrivate))
                    return
                }
                // Past the cap the Route refuses to share and says so: the selection stays, to be
                // trimmed. (There are never more URIs than IDs.)
                if (ids.size <= MAX_SHARE_COUNT) clearSelection()
                // GetShareItems already keeps only visible items (the same rule as FilterVisible).
                viewModelScope.launch {
                    val items = getShareItems(ids)
                    if (items.isNotEmpty()) emit(Effect.Share(items))
                }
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

            // Vault items are deleted through plan Task 18 (their own confirmation, no bin); until
            // then a selection holding one is refused whole, never sent to the MediaStore trash.
            Intent.DeleteSelected -> if (currentState.selection.any(::isVaultId)) {
                emit(Effect.ShowMessage(TrashMessage.NotAvailableForPrivate))
            } else {
                launchConsent(clearSelectionOnApproval = true) {
                    val ids = filterVisible(currentState.selection)
                    if (ids.isEmpty()) null else trashActions.moveToTrash(ids)
                }
            }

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
