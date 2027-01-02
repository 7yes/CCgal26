package com.syes.mgalery.feature.grid

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.LocalOffer
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.PagingData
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
import com.syes.mgalery.designsystem.component.SelectionTopBar
import com.syes.mgalery.designsystem.theme.VeilTheme
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.domain.model.MediaTypeFilter
import com.syes.mgalery.domain.policy.TimelineGroup
import com.syes.mgalery.feature.grid.GridContract.Effect
import com.syes.mgalery.feature.grid.GridContract.Intent
import com.syes.mgalery.feature.grid.GridContract.State
import kotlinx.coroutines.flow.flowOf

@Composable
fun GridRoute(
    filter: MediaFilter,
    title: String,
    onOpenViewer: (Long, MediaTypeFilter) -> Unit,
    onOpenTagPicker: (List<Long>) -> Unit,
    modifier: Modifier = Modifier,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    banner: @Composable () -> Unit = {},
    contentWindowInsets: WindowInsets = ScaffoldDefaults.contentWindowInsets,
    viewModel: GridViewModel = hiltViewModel<GridViewModel, GridViewModel.Factory>(
        key = filter.toString(),
    ) {
        it.create(filter)
    },
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val photos = viewModel.photos.collectAsLazyPagingItems()
    val snackbarHostState = remember { SnackbarHostState() }
    val share = rememberMediaSharer(snackbarHostState)
    val showMessage = rememberTrashMessages(snackbarHostState) { mediaIds ->
        viewModel.onIntent(Intent.UndoTrash(mediaIds))
    }
    val launchConsent = rememberConsentLauncher { granted ->
        viewModel.onIntent(Intent.ConsentResult(granted))
    }
    LifecycleResumeEffect(viewModel) {
        viewModel.onIntent(Intent.Resumed)
        onPauseOrDispose { }
    }
    CollectEffects(viewModel.effects) { effect ->
        when (effect) {
            is Effect.OpenViewer -> onOpenViewer(effect.mediaId, effect.type)
            Effect.RefreshPhotos -> photos.refresh()
            is Effect.Share -> share(effect.items)
            is Effect.OpenTagPicker -> onOpenTagPicker(effect.mediaIds)
            is Effect.LaunchConsent -> launchConsent(effect.request)
            is Effect.ShowMessage -> showMessage(effect.message)
        }
    }
    GridScreen(
        title = title,
        state = state,
        photos = photos,
        onIntent = viewModel::onIntent,
        modifier = modifier,
        navigationIcon = navigationIcon,
        actions = actions,
        banner = banner,
        contentWindowInsets = contentWindowInsets,
        snackbarHostState = snackbarHostState,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GridScreen(
    title: String,
    state: State,
    photos: LazyPagingItems<TimelineItem>,
    onIntent: (Intent) -> Unit,
    modifier: Modifier = Modifier,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    banner: @Composable () -> Unit = {},
    contentWindowInsets: WindowInsets = ScaffoldDefaults.contentWindowInsets,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    BackHandler(enabled = state.selecting) { onIntent(Intent.ClearSelection) }
    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            // Both bars share scrollBehavior: the swap keeps the height, the grid doesn't move.
            if (state.selecting) {
                SelectionTopBar(
                    count = state.selection.size,
                    onClear = { onIntent(Intent.ClearSelection) },
                    scrollBehavior = scrollBehavior,
                ) {
                    IconButton(onClick = { onIntent(Intent.ShareSelected) }) {
                        Icon(
                            Icons.Outlined.Share,
                            contentDescription = stringResource(R.string.action_share),
                        )
                    }
                    IconButton(onClick = { onIntent(Intent.TagSelected) }) {
                        Icon(
                            Icons.Outlined.LocalOffer,
                            contentDescription = stringResource(R.string.action_tag),
                        )
                    }
                    IconButton(onClick = { onIntent(Intent.FavoriteSelected) }) {
                        Icon(
                            Icons.Outlined.FavoriteBorder,
                            contentDescription = stringResource(R.string.action_favorite),
                        )
                    }
                    IconButton(onClick = { onIntent(Intent.DeleteSelected) }) {
                        Icon(
                            Icons.Outlined.Delete,
                            contentDescription = stringResource(R.string.action_delete),
                        )
                    }
                }
            } else {
                LargeTopAppBar(
                    title = { Text(title) },
                    navigationIcon = navigationIcon,
                    actions = actions,
                    scrollBehavior = scrollBehavior,
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        contentWindowInsets = contentWindowInsets,
    ) { padding ->
        Column(Modifier.padding(padding)) {
            banner()
            // Always in place (disabled while selecting) so the grid never shifts under the bars.
            TypeChips(
                selected = state.type,
                enabled = !state.selecting,
                onSelect = { onIntent(Intent.TypeSelected(it)) },
            )
            if (photos.isLoadedEmpty) {
                when (state.type) {
                    MediaTypeFilter.All -> EmptyState(
                        icon = Icons.Outlined.PhotoLibrary,
                        title = stringResource(R.string.grid_empty),
                    )

                    MediaTypeFilter.Photos -> EmptyState(
                        icon = Icons.Outlined.PhotoLibrary,
                        title = stringResource(R.string.grid_empty_photos),
                    )

                    MediaTypeFilter.Videos -> EmptyState(
                        icon = Icons.Outlined.VideoLibrary,
                        title = stringResource(R.string.grid_empty_videos),
                    )
                }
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

/** All / Photos / Videos: single-choice chips (each keeps the 48 dp touch target). */
@Composable
private fun TypeChips(
    selected: MediaTypeFilter,
    enabled: Boolean,
    onSelect: (MediaTypeFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyRow(
        modifier = modifier.selectableGroup(),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(MediaTypeFilter.entries) { type ->
            FilterChip(
                selected = type == selected,
                onClick = { onSelect(type) },
                enabled = enabled,
                label = {
                    Text(
                        stringResource(
                            when (type) {
                                MediaTypeFilter.All -> R.string.grid_filter_all
                                MediaTypeFilter.Photos -> R.string.grid_filter_photos
                                MediaTypeFilter.Videos -> R.string.grid_filter_videos
                            },
                        ),
                    )
                },
            )
        }
    }
}

@PreviewLightDark
@Composable
private fun GridScreenPreview() {
    val photos = flowOf(
        PagingData.from(
            listOf<TimelineItem>(
                TimelineItem.Header(TimelineGroup.Today, 1),
                TimelineItem.Header(TimelineGroup.Yesterday, 2),
            ),
        ),
    ).collectAsLazyPagingItems()
    VeilTheme {
        GridScreen(title = "Photos", state = State(columns = 3), photos = photos, onIntent = {})
    }
}

@PreviewLightDark
@Composable
private fun GridSelectionPreview() {
    val photos = flowOf(
        PagingData.from(
            listOf<TimelineItem>(
                TimelineItem.Header(TimelineGroup.Today, 1),
                TimelineItem.Photo(previewPhoto(1)),
                TimelineItem.Photo(previewPhoto(2)),
                TimelineItem.Photo(previewPhoto(3)),
            ),
        ),
    ).collectAsLazyPagingItems()
    VeilTheme {
        GridScreen(
            title = "Photos",
            state = State(columns = 3, selection = setOf(1L, 3L)),
            photos = photos,
            onIntent = {},
        )
    }
}

/** `:domain`'s `mediaItem` builder is a test fixture, invisible to main code. */
internal fun previewPhoto(id: Long) = MediaItem(
    id = id,
    uri = "content://media/external_primary/images/media/$id",
    name = "IMG_$id.jpg",
    takenAt = 0,
    size = 0,
    width = 4_000,
    height = 3_000,
    mimeType = "image/jpeg",
    bucketId = 1,
    bucketName = "Camera",
    isFavorite = false,
)
