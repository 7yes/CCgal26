package com.syes.mgalery.feature.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.LocalOffer
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.PagingData
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import com.syes.mgalery.R
import com.syes.mgalery.core.mvi.CollectEffects
import com.syes.mgalery.core.paging.isLoadedEmpty
import com.syes.mgalery.designsystem.component.EmptyState
import com.syes.mgalery.designsystem.theme.VeilTheme
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.feature.grid.PhotoGrid
import com.syes.mgalery.feature.grid.TimelineItem
import com.syes.mgalery.feature.grid.previewPhoto
import com.syes.mgalery.feature.search.SearchContract.Effect
import com.syes.mgalery.feature.search.SearchContract.Intent
import com.syes.mgalery.feature.search.SearchContract.State
import kotlinx.coroutines.flow.flowOf

@Composable
fun SearchRoute(
    onOpenViewer: (tagIds: List<Long>, mediaId: Long) -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
    banner: @Composable () -> Unit = {},
    contentWindowInsets: WindowInsets = ScaffoldDefaults.contentWindowInsets,
    viewModel: SearchViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val results = viewModel.results.collectAsLazyPagingItems()
    CollectEffects(viewModel.effects) { effect ->
        when (effect) {
            is Effect.OpenViewer -> onOpenViewer(effect.tagIds, effect.mediaId)
        }
    }
    SearchScreen(
        state = state,
        results = results,
        onIntent = viewModel::onIntent,
        modifier = modifier,
        actions = actions,
        banner = banner,
        contentWindowInsets = contentWindowInsets,
    )
}

/** Spec §6.3: the text field filters the chips; selected chips (AND) list the matching photos. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    state: State,
    results: LazyPagingItems<TimelineItem>,
    onIntent: (Intent) -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
    banner: @Composable () -> Unit = {},
    contentWindowInsets: WindowInsets = ScaffoldDefaults.contentWindowInsets,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(
                title = { Text(stringResource(R.string.tab_search)) },
                actions = actions,
                scrollBehavior = scrollBehavior,
            )
        },
        contentWindowInsets = contentWindowInsets,
    ) { padding ->
        Column(Modifier.padding(padding)) {
            banner()
            when {
                // First load pending: nothing, rather than a flash of the empty state.
                !state.loaded -> Unit

                !state.hasTags -> EmptyState(
                    icon = Icons.Outlined.LocalOffer,
                    title = stringResource(R.string.tags_empty),
                    message = stringResource(R.string.tags_empty_body),
                )

                else -> {
                    TagFilter(state, onIntent)
                    SearchResults(state, results, onIntent)
                }
            }
        }
    }
}

@Composable
private fun TagFilter(state: State, onIntent: (Intent) -> Unit) {
    // The field owns its text: echoing it back from the ViewModel's state can drop or reorder
    // characters (fast typing, composing keyboards). The ViewModel hears every change; the text
    // only follows it when the ViewModel has none (a restored process starts unfiltered).
    var text by rememberSaveable { mutableStateOf(state.query) }
    LaunchedEffect(state.query) {
        if (state.query.isEmpty() && text.isNotEmpty()) text = ""
    }
    OutlinedTextField(
        value = text,
        onValueChange = {
            text = it
            onIntent(Intent.QueryChanged(it))
        },
        placeholder = { Text(stringResource(R.string.search_filter)) },
        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
        trailingIcon = if (text.isNotEmpty()) {
            {
                IconButton(
                    onClick = {
                        text = ""
                        onIntent(Intent.QueryChanged(""))
                    },
                ) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = stringResource(R.string.search_clear_filter),
                    )
                }
            }
        } else {
            null
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    )
    if (state.chips.isEmpty()) {
        Text(
            stringResource(R.string.search_no_tags_match, state.query.trim()),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
    } else {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(state.chips, key = { it.id }) { tag ->
                val selected = tag.id in state.selected
                FilterChip(
                    selected = selected,
                    onClick = { onIntent(Intent.TagToggled(tag.id)) },
                    label = { Text(tag.name) },
                    leadingIcon = if (selected) {
                        {
                            Icon(
                                Icons.Filled.Check,
                                contentDescription = null,
                                modifier = Modifier.size(FilterChipDefaults.IconSize),
                            )
                        }
                    } else {
                        null
                    },
                    trailingIcon = if (tag.isPrivate) {
                        {
                            Icon(
                                Icons.Outlined.Lock,
                                contentDescription = stringResource(R.string.private_badge),
                                modifier = Modifier.size(FilterChipDefaults.IconSize),
                            )
                        }
                    } else {
                        null
                    },
                )
            }
        }
    }
}

@Composable
private fun SearchResults(
    state: State,
    results: LazyPagingItems<TimelineItem>,
    onIntent: (Intent) -> Unit,
) {
    when {
        state.selected.isEmpty() -> EmptyState(
            icon = Icons.Outlined.Search,
            title = stringResource(R.string.search_pick),
            message = stringResource(R.string.search_pick_body),
        )

        results.isLoadedEmpty -> EmptyState(
            icon = Icons.Outlined.SearchOff,
            title = stringResource(R.string.search_no_results),
        )

        else -> PhotoGrid(
            items = results,
            columns = state.columns,
            onColumnsChange = { onIntent(Intent.ColumnsChanged(it)) },
            onPhotoClick = { onIntent(Intent.PhotoClicked(it.id)) },
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

@PreviewLightDark
@Composable
private fun SearchScreenPreview() {
    val beach = Tag(2, "Beach", isPrivate = false, isBuiltIn = false)
    val dogs = Tag(3, "Dogs", isPrivate = false, isBuiltIn = false)
    val results = flowOf(
        PagingData.from(
            listOf<TimelineItem>(
                TimelineItem.Photo(previewPhoto(1)),
                TimelineItem.Photo(previewPhoto(2)),
            ),
        ),
    ).collectAsLazyPagingItems()
    VeilTheme {
        SearchScreen(
            state = State(
                columns = 3,
                chips = listOf(beach, dogs),
                selected = setOf(beach.id),
                loaded = true,
                hasTags = true,
            ),
            results = results,
            onIntent = {},
        )
    }
}
