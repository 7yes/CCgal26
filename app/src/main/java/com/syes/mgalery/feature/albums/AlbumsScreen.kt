package com.syes.mgalery.feature.albums

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syes.mgalery.R
import com.syes.mgalery.core.mvi.CollectEffects
import com.syes.mgalery.designsystem.component.MediaThumbnailImage
import com.syes.mgalery.designsystem.component.SectionTitle
import com.syes.mgalery.designsystem.theme.VeilTheme
import com.syes.mgalery.domain.model.Album
import com.syes.mgalery.domain.model.Albums
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.feature.albums.AlbumsContract.Effect
import com.syes.mgalery.feature.albums.AlbumsContract.Intent
import com.syes.mgalery.feature.albums.AlbumsContract.State

@Composable
fun AlbumsRoute(
    onOpenAlbum: (Album) -> Unit,
    onOpenBin: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
    banner: @Composable () -> Unit = {},
    contentWindowInsets: WindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal),
    viewModel: AlbumsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    CollectEffects(viewModel.effects) { effect ->
        when (effect) {
            is Effect.OpenAlbum -> onOpenAlbum(effect.album)
            Effect.OpenBin -> onOpenBin()
        }
    }
    AlbumsScreen(
        state = state,
        onIntent = viewModel::onIntent,
        modifier = modifier,
        actions = actions,
        banner = banner,
        contentWindowInsets = contentWindowInsets,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlbumsScreen(
    state: State,
    onIntent: (Intent) -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
    banner: @Composable () -> Unit = {},
    contentWindowInsets: WindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal),
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(
                title = { Text(stringResource(R.string.tab_albums)) },
                actions = actions,
                scrollBehavior = scrollBehavior,
            )
        },
        contentWindowInsets = contentWindowInsets,
    ) { padding ->
        Column(Modifier.padding(padding)) {
            banner()
            state.albums?.let { albums -> AlbumsGrid(albums, state.binCount, onIntent) }
        }
    }
}

@Composable
private fun AlbumsGrid(albums: Albums, binCount: Int, onIntent: (Intent) -> Unit) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 150.dp),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        fullWidth { SectionTitle(stringResource(R.string.albums_collections)) }
        item(key = "all") {
            AlbumCard(stringResource(R.string.album_all), albums.all) {
                onIntent(Intent.AlbumClicked(albums.all))
            }
        }
        item(key = "favorites") {
            AlbumCard(stringResource(R.string.album_favorites), albums.favorites) {
                onIntent(Intent.AlbumClicked(albums.favorites))
            }
        }
        item(key = "bin") { BinCard(binCount) { onIntent(Intent.BinClicked) } }
        fullWidth { SectionTitle(stringResource(R.string.albums_folders)) }
        if (albums.folders.isEmpty()) {
            fullWidth {
                Text(
                    stringResource(R.string.albums_no_folders),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        items(albums.folders, key = { it.filter.toString() }) { album ->
            AlbumCard(album.name.orEmpty(), album) { onIntent(Intent.AlbumClicked(album)) }
        }
    }
}

private fun LazyGridScope.fullWidth(content: @Composable LazyGridItemScope.() -> Unit) =
    item(span = { GridItemSpan(maxLineSpan) }, content = content)

@Composable
private fun AlbumCard(title: String, album: Album, onClick: () -> Unit) {
    AlbumTile(title = title, count = album.count, onClick = onClick) {
        val cover = album.coverUri
        if (cover != null) {
            MediaThumbnailImage(
                uri = cover,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant))
        }
    }
}

private const val BADGE_MAX_COUNT = 999

/** Recycle bin collection (spec §6.3): an icon with a badge counting what is in the bin. */
@Composable
private fun BinCard(count: Int, onClick: () -> Unit) {
    AlbumTile(title = stringResource(R.string.bin_title), count = count, onClick = onClick) {
        Box(
            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            BadgedBox(
                badge = {
                    if (count > 0) {
                        // Decorative: TalkBack reads the count under the title.
                        Badge(Modifier.clearAndSetSemantics {}) {
                            Text(
                                if (count > BADGE_MAX_COUNT) "$BADGE_MAX_COUNT+" else "$count",
                            )
                        }
                    }
                },
            ) {
                Icon(
                    Icons.Outlined.Delete,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(40.dp),
                )
            }
        }
    }
}

/** 16 dp card: [cover] with a bottom scrim holding the name and the count (spec §6.4). */
@Composable
private fun AlbumTile(
    title: String,
    count: Int,
    onClick: () -> Unit,
    cover: @Composable () -> Unit,
) {
    Box(
        Modifier
            .aspectRatio(1f)
            .clip(MaterialTheme.shapes.large)
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        cover()
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.6f)),
                    ),
                )
                .padding(12.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                pluralStringResource(R.plurals.album_count, count, count),
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.85f),
            )
        }
    }
}

@PreviewLightDark
@Composable
private fun AlbumsScreenPreview() {
    val albums = Albums(
        all = Album(MediaFilter.All, name = null, coverUri = null, count = 1_204),
        favorites = Album(MediaFilter.Favorites, name = null, coverUri = null, count = 12),
        folders = listOf(
            Album(MediaFilter.Folder(1), name = "Camera", coverUri = null, count = 980),
            Album(MediaFilter.Folder(2), name = "WhatsApp Images", coverUri = null, count = 224),
        ),
    )
    VeilTheme { AlbumsScreen(state = State(albums, binCount = 3), onIntent = {}) }
}
