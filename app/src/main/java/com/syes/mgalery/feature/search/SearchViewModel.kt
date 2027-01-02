package com.syes.mgalery.feature.search

import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.policy.TagNamePolicy
import com.syes.mgalery.domain.usecase.privacy.ObserveSearchTags
import com.syes.mgalery.domain.usecase.settings.ObserveAppSettings
import com.syes.mgalery.domain.usecase.settings.SetGridColumns
import com.syes.mgalery.domain.usecase.tag.ObserveTagSearch
import com.syes.mgalery.feature.grid.TimelineItem
import com.syes.mgalery.feature.grid.toggled
import com.syes.mgalery.feature.grid.withoutHeaders
import com.syes.mgalery.feature.search.SearchContract.Effect
import com.syes.mgalery.feature.search.SearchContract.Intent
import com.syes.mgalery.feature.search.SearchContract.State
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
 * Spec §3.3 / §6.3: the text filters the chips, the selected chips (AND) list the photos carrying
 * all of them, newest first. Chips are regular tags plus private tags while Veil reveals them; a
 * chip that stops being revealed leaves the selection like a deleted tag. Lives in Home's entry,
 * so it survives tab switches and rotation.
 */
@HiltViewModel
class SearchViewModel @Inject constructor(
    observeSearchTags: ObserveSearchTags,
    observeTagSearch: ObserveTagSearch,
    observeAppSettings: ObserveAppSettings,
    private val setGridColumns: SetGridColumns,
) : MviViewModel<State, Intent, Effect>(State()) {

    private val query = MutableStateFlow("")
    private val selected = MutableStateFlow<Set<Long>>(emptySet())

    /** Pictures carrying every selected tag, newest first; empty while nothing is selected. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val results: Flow<PagingData<TimelineItem>> = selected
        .flatMapLatest { tagIds -> observeTagSearch(tagIds) }
        .map { it.withoutHeaders() }
        .cachedIn(viewModelScope)

    init {
        observeAppSettings()
            .map { it.gridColumns }
            .distinctUntilChanged()
            .onEach { columns -> reduce { copy(columns = columns) } }
            .launchIn(viewModelScope)
        combine(observeSearchTags(), query, selected) { tags, text, picked ->
            // A tag deleted in the Tag manager leaves the search: its chip is gone, so it
            // couldn't be unpicked, and the AND rule would match nothing.
            val existing = tags.mapTo(HashSet()) { it.id }
            val kept: Set<Long> = picked.filterTo(LinkedHashSet()) { it in existing }
            if (kept != picked) selected.value = kept
            val name = TagNamePolicy.clean(text)
            val chips = tags.filter { it.id in kept } +
                tags.filter { it.id !in kept && it.name.contains(name, ignoreCase = true) }
            Listing(chips, kept, hasTags = tags.isNotEmpty())
        }
            .onEach { listing ->
                reduce {
                    copy(
                        chips = listing.chips,
                        selected = listing.selected,
                        hasTags = listing.hasTags,
                        loaded = true,
                    )
                }
            }
            .launchIn(viewModelScope)
    }

    override fun handleIntent(intent: Intent) {
        when (intent) {
            is Intent.QueryChanged -> {
                reduce { copy(query = intent.query) }
                query.value = intent.query
            }

            is Intent.TagToggled -> selected.value = selected.value.toggled(intent.tagId)

            is Intent.ColumnsChanged -> viewModelScope.launch { setGridColumns(intent.columns) }

            is Intent.PhotoClicked ->
                emit(Effect.OpenViewer(selected.value.sorted(), intent.mediaId))
        }
    }

    private data class Listing(val chips: List<Tag>, val selected: Set<Long>, val hasTags: Boolean)
}
