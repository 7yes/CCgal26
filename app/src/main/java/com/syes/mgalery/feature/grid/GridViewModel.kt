package com.syes.mgalery.feature.grid

import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.usecase.media.ObservePagedMedia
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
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
    private val clock: Clock,
) : MviViewModel<State, Intent, Effect>(State()) {

    /** The day the current date headers were built for. */
    @Volatile
    private var headersDate: LocalDate = LocalDate.now(clock)

    val photos: Flow<PagingData<TimelineItem>> = observePagedMedia(filter)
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
    }

    override fun handleIntent(intent: Intent) {
        when (intent) {
            is Intent.ColumnsChanged -> viewModelScope.launch { setGridColumns(intent.columns) }

            is Intent.PhotoClicked -> emit(Effect.OpenViewer(intent.mediaId))

            // The app may have sat in the background past midnight.
            Intent.Resumed -> if (LocalDate.now(clock) != headersDate) emit(Effect.RefreshPhotos)
        }
    }

    @AssistedFactory
    interface Factory {
        fun create(filter: MediaFilter): GridViewModel
    }
}
