package com.syes.mgalery.keys.browse

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import com.syes.mgalery.R
import com.syes.mgalery.core.mvi.CollectEffects
import com.syes.mgalery.core.paging.isLoadedEmpty
import com.syes.mgalery.designsystem.component.EmptyState
import com.syes.mgalery.feature.grid.PhotoGrid
import com.syes.mgalery.feature.grid.TimelineItem
import com.syes.mgalery.keys.browse.PrivateBrowserContract.Effect
import com.syes.mgalery.keys.browse.PrivateBrowserContract.Intent
import com.syes.mgalery.keys.browse.PrivateBrowserContract.State

@Composable
fun PrivateBrowserRoute(
    onOpenPhoto: (tagId: Long?, mediaId: Long) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: PrivateBrowserViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val photos = viewModel.photos.collectAsLazyPagingItems()
    CollectEffects(viewModel.effects) { effect ->
        when (effect) {
            is Effect.OpenViewer -> onOpenPhoto(effect.tagId, effect.mediaId)
        }
    }
    PrivateBrowserScreen(
        state = state,
        photos = photos,
        onIntent = viewModel::onIntent,
        modifier = modifier,
    )
}

/** Single-select chips (All private + each private tag) over the shared photo grid. */
@Composable
fun PrivateBrowserScreen(
    state: State,
    photos: LazyPagingItems<TimelineItem>,
    onIntent: (Intent) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "all") {
                BrowseChip(
                    label = stringResource(R.string.keys_browse_all),
                    selected = state.selectedTagId == null,
                    onClick = { onIntent(Intent.TagSelected(null)) },
                )
            }
            items(state.tags, key = { it.id }) { tag ->
                BrowseChip(
                    label = tag.name,
                    selected = tag.id == state.selectedTagId,
                    onClick = { onIntent(Intent.TagSelected(tag.id)) },
                )
            }
        }
        if (photos.isLoadedEmpty) {
            EmptyState(
                icon = Icons.Outlined.Lock,
                title = stringResource(R.string.keys_browse_empty),
            )
        } else {
            PhotoGrid(
                items = photos,
                columns = state.columns,
                onColumnsChange = { onIntent(Intent.ColumnsChanged(it)) },
                onPhotoClick = { onIntent(Intent.PhotoClicked(it.id)) },
            )
        }
    }
}

@Composable
private fun BrowseChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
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
    )
}
