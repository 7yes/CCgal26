package com.syes.mgalery.feature.grid

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.PagingData
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import com.syes.mgalery.R
import com.syes.mgalery.core.mvi.CollectEffects
import com.syes.mgalery.core.paging.isLoadedEmpty
import com.syes.mgalery.designsystem.component.EmptyState
import com.syes.mgalery.designsystem.theme.VeilTheme
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.policy.TimelineGroup
import com.syes.mgalery.feature.grid.GridContract.Effect
import com.syes.mgalery.feature.grid.GridContract.Intent
import com.syes.mgalery.feature.grid.GridContract.State
import kotlinx.coroutines.flow.flowOf

@Composable
fun GridRoute(
    filter: MediaFilter,
    title: String,
    onOpenViewer: (Long) -> Unit,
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
    LifecycleResumeEffect(viewModel) {
        viewModel.onIntent(Intent.Resumed)
        onPauseOrDispose { }
    }
    CollectEffects(viewModel.effects) { effect ->
        when (effect) {
            is Effect.OpenViewer -> onOpenViewer(effect.mediaId)
            Effect.RefreshPhotos -> photos.refresh()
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
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(
                title = { Text(title) },
                navigationIcon = navigationIcon,
                actions = actions,
                scrollBehavior = scrollBehavior,
            )
        },
        contentWindowInsets = contentWindowInsets,
    ) { padding ->
        Column(Modifier.padding(padding)) {
            banner()
            if (photos.isLoadedEmpty) {
                EmptyState(
                    icon = Icons.Outlined.PhotoLibrary,
                    title = stringResource(R.string.grid_empty),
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
