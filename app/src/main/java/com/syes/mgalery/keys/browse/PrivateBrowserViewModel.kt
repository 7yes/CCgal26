package com.syes.mgalery.keys.browse

import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.domain.model.TagScope
import com.syes.mgalery.domain.usecase.media.ObservePrivateMedia
import com.syes.mgalery.domain.usecase.settings.ObserveAppSettings
import com.syes.mgalery.domain.usecase.settings.SetGridColumns
import com.syes.mgalery.domain.usecase.tag.ObserveTags
import com.syes.mgalery.feature.grid.TimelineItem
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
) : MviViewModel<State, Intent, Effect>(State()) {

    private val selected = MutableStateFlow<Long?>(null)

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
            is Intent.TagSelected -> selected.value = intent.tagId
            is Intent.ColumnsChanged -> viewModelScope.launch { setGridColumns(intent.columns) }
            is Intent.PhotoClicked -> emit(Effect.OpenViewer(selected.value, intent.mediaId))
        }
    }
}
