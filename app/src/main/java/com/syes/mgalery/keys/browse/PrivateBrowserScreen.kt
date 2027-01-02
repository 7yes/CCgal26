package com.syes.mgalery.keys.browse

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import com.syes.mgalery.R
import com.syes.mgalery.core.consent.rememberConsentLauncher
import com.syes.mgalery.core.mvi.CollectEffects
import com.syes.mgalery.core.paging.isLoadedEmpty
import com.syes.mgalery.core.share.rememberMediaSharer
import com.syes.mgalery.core.trash.rememberTrashMessages
import com.syes.mgalery.core.vault.VaultDeleteDialog
import com.syes.mgalery.core.vault.VaultShareDialog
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
    val snackbarHostState = remember { SnackbarHostState() }
    val showMessage = rememberTrashMessages(snackbarHostState) { mediaIds ->
        viewModel.onIntent(Intent.UndoTrash(mediaIds))
    }
    val launchConsent = rememberConsentLauncher { granted ->
        viewModel.onIntent(Intent.ConsentResult(granted))
    }
    val share = rememberMediaSharer(snackbarHostState)
    CollectEffects(viewModel.effects) { effect ->
        when (effect) {
            is Effect.Share -> share(effect.items)
            is Effect.OpenViewer -> onOpenPhoto(effect.tagId, effect.mediaId)
            is Effect.LaunchConsent -> launchConsent(effect.request)
            is Effect.ShowMessage -> showMessage(effect.message)
        }
    }
    PrivateBrowserScreen(
        state = state,
        photos = photos,
        onIntent = viewModel::onIntent,
        modifier = modifier,
        snackbarHostState = snackbarHostState,
    )
}

/**
 * Single-select chips (All private + each private tag) over the shared photo grid. A long press
 * starts a selection; its bar (replacing the chips) deletes: ordinary private pictures go to the
 * Recycle bin, vault items are erased for good after a confirmation.
 */
@Composable
fun PrivateBrowserScreen(
    state: State,
    photos: LazyPagingItems<TimelineItem>,
    onIntent: (Intent) -> Unit,
    modifier: Modifier = Modifier,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
) {
    BackHandler(enabled = state.selecting) { onIntent(Intent.ClearSelection) }
    Box(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            if (state.selecting) {
                SelectionBar(
                    count = state.selection.size,
                    onClear = { onIntent(Intent.ClearSelection) },
                    onShare = { onIntent(Intent.ShareSelected) },
                    onDelete = { onIntent(Intent.DeleteSelected) },
                )
            } else {
                TagChips(state = state, onIntent = onIntent)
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
                    selection = state.selection,
                    onSelectionChange = { onIntent(Intent.SelectionChanged(it)) },
                )
            }
        }
        SnackbarHost(snackbarHostState, Modifier.align(Alignment.BottomCenter))
    }
    state.confirmDelete?.let { confirm ->
        VaultDeleteDialog(
            confirm = confirm,
            onConfirm = { onIntent(Intent.DeleteConfirmed) },
            onDismiss = { onIntent(Intent.DeleteDismissed) },
        )
    }
    if (state.confirmShare) {
        VaultShareDialog(
            onConfirm = { onIntent(Intent.ShareConfirmed) },
            onDismiss = { onIntent(Intent.ShareDismissed) },
        )
    }
}

@Composable
private fun TagChips(state: State, onIntent: (Intent) -> Unit) {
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
}

/** Same height as the chip row, so the grid does not jump when a selection starts. */
@Composable
private fun SelectionBar(
    count: Int,
    onClear: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onClear) {
            Icon(
                Icons.Filled.Close,
                contentDescription = stringResource(R.string.action_clear_selection),
            )
        }
        Text(
            pluralStringResource(R.plurals.selection_count, count, count),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
        )
        IconButton(onClick = onShare) {
            Icon(
                Icons.Outlined.Share,
                contentDescription = stringResource(R.string.action_share),
            )
        }
        IconButton(onClick = onDelete) {
            Icon(
                Icons.Outlined.Delete,
                contentDescription = stringResource(R.string.action_delete),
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
