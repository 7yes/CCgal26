package com.syes.mgalery.feature.bin

import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.core.trash.TrashActions
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.domain.usecase.privacy.ObserveLockState
import com.syes.mgalery.domain.usecase.settings.ObserveAppSettings
import com.syes.mgalery.domain.usecase.settings.SetGridColumns
import com.syes.mgalery.domain.usecase.trash.ObservePagedTrash
import com.syes.mgalery.feature.bin.BinContract.Confirm
import com.syes.mgalery.feature.bin.BinContract.Effect
import com.syes.mgalery.feature.bin.BinContract.Intent
import com.syes.mgalery.feature.bin.BinContract.State
import com.syes.mgalery.feature.grid.TimelineItem
import com.syes.mgalery.feature.grid.toggled
import com.syes.mgalery.feature.grid.withoutHeaders
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

@HiltViewModel
class BinViewModel @Inject constructor(
    observePagedTrash: ObservePagedTrash,
    observeAppSettings: ObserveAppSettings,
    private val setGridColumns: SetGridColumns,
    private val trashActions: TrashActions,
    observeLockState: ObserveLockState,
) : MviViewModel<State, Intent, Effect>(State()) {

    val photos: Flow<PagingData<TimelineItem>> = observePagedTrash()
        .map { it.withoutHeaders() }
        .cachedIn(viewModelScope)

    init {
        observeAppSettings()
            .map { it.gridColumns }
            .distinctUntilChanged()
            .onEach { columns -> reduce { copy(columns = columns) } }
            .launchIn(viewModelScope)
        // Per-item bin lookups aren't filtered by the lock, so a selection made while unlocked
        // must not outlive it (nor a delete confirmation counting it).
        observeLockState()
            .filter { it == LockState.LOCKED }
            .onEach {
                reduce {
                    copy(
                        selection = emptySet(),
                        confirm = confirm.takeUnless { it is Confirm.DeleteSelected },
                    )
                }
            }
            .launchIn(viewModelScope)
    }

    override fun handleIntent(intent: Intent) {
        when (intent) {
            is Intent.ColumnsChanged -> viewModelScope.launch { setGridColumns(intent.columns) }

            is Intent.PhotoClicked -> reduce { copy(selection = selection.toggled(intent.mediaId)) }

            is Intent.SelectionChanged -> reduce { copy(selection = intent.mediaIds) }

            Intent.ClearSelection -> reduce { copy(selection = emptySet()) }

            Intent.RestoreSelected -> launchConsent { trashActions.restore(currentState.selection) }

            Intent.RestoreAll -> launchConsent { trashActions.restoreAll() }

            Intent.DeleteSelected ->
                reduce { copy(confirm = Confirm.DeleteSelected(selection.size)) }

            Intent.EmptyBin -> reduce { copy(confirm = Confirm.EmptyBin) }

            Intent.ConfirmDismissed -> reduce { copy(confirm = null) }

            Intent.Confirmed -> {
                val confirm = currentState.confirm ?: return
                reduce { copy(confirm = null) }
                when (confirm) {
                    is Confirm.DeleteSelected ->
                        launchConsent { trashActions.deleteForever(currentState.selection) }

                    Confirm.EmptyBin -> launchConsent { trashActions.emptyTrash() }
                }
            }

            is Intent.ConsentResult -> {
                // Approved: MediaStore already changed. A declined request keeps the selection.
                if (intent.granted) reduce { copy(selection = emptySet()) }
                viewModelScope.launch {
                    trashActions.onResult(intent.granted)?.let { emit(Effect.ShowMessage(it)) }
                }
            }
        }
    }

    private fun launchConsent(request: suspend () -> ConsentRequest?) {
        viewModelScope.launch { request()?.let { emit(Effect.LaunchConsent(it)) } }
    }
}
