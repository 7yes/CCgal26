package com.syes.mgalery.feature.viewer

import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.LocalOffer
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import com.syes.mgalery.R
import com.syes.mgalery.core.consent.rememberConsentLauncher
import com.syes.mgalery.core.image.thumbnailCacheKey
import com.syes.mgalery.core.mvi.CollectEffects
import com.syes.mgalery.core.paging.isLoadedEmpty
import com.syes.mgalery.core.paging.peekOrNull
import com.syes.mgalery.core.privacy.LocalHidePrivate
import com.syes.mgalery.core.share.rememberImageSharer
import com.syes.mgalery.core.trash.rememberTrashMessages
import com.syes.mgalery.core.ui.sharedMediaElement
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.domain.model.MediaTypeFilter
import com.syes.mgalery.feature.viewer.ViewerContract.Effect
import com.syes.mgalery.feature.viewer.ViewerContract.Intent
import com.syes.mgalery.feature.viewer.ViewerContract.State
import me.saket.telephoto.zoomable.coil3.ZoomableAsyncImage

private val ScrimColor = Color.Black.copy(alpha = 0.45f)

/** The bottom action row's height (48 dp buttons + 2 × 8 dp padding): the snackbar sits above it. */
private val BottomBarHeight = 64.dp

@Composable
fun ViewerRoute(
    filter: MediaFilter,
    mediaId: Long,
    onBack: () -> Unit,
    onOpenDetails: (Long) -> Unit,
    onOpenTags: (Long) -> Unit,
    onCurrentMediaChanged: (Long?) -> Unit,
    type: MediaTypeFilter = MediaTypeFilter.All,
    viewModel: ViewerViewModel = hiltViewModel<ViewerViewModel, ViewerViewModel.Factory> {
        it.create(filter, mediaId, type)
    },
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val photos = viewModel.photos.collectAsLazyPagingItems()
    val snackbarHostState = remember { SnackbarHostState() }
    val share = rememberImageSharer(snackbarHostState)
    val showMessage = rememberTrashMessages(snackbarHostState) { mediaIds ->
        viewModel.onIntent(Intent.UndoTrash(mediaIds))
    }
    val launchConsent = rememberConsentLauncher { granted ->
        viewModel.onIntent(Intent.ConsentResult(granted))
    }
    CollectEffects(viewModel.effects) { effect ->
        when (effect) {
            is Effect.OpenDetails -> onOpenDetails(effect.mediaId)
            is Effect.OpenTags -> onOpenTags(effect.mediaId)
            is Effect.Share -> share(effect.uris)
            is Effect.LaunchConsent -> launchConsent(effect.request)
            is Effect.ShowMessage -> showMessage(effect.message)
            Effect.Close -> onBack()
        }
    }
    val emptied = photos.isLoadedEmpty
    LaunchedEffect(emptied) {
        if (emptied) viewModel.onIntent(Intent.ListEmptied)
    }
    ImmersiveSystemBars(visible = state.chromeVisible)
    ViewerScreen(
        state = state,
        photos = photos,
        onIntent = viewModel::onIntent,
        onBack = onBack,
        onCurrentMediaChanged = onCurrentMediaChanged,
        snackbarHostState = snackbarHostState,
    )
}

/**
 * Black full-screen pager; pinch / double-tap zoom come from Telephoto. A tap toggles the chrome.
 * Pictures deleted elsewhere (or moved to the bin here) drop out when Room invalidates the page.
 */
@Composable
fun ViewerScreen(
    state: State,
    photos: LazyPagingItems<MediaItem>,
    onIntent: (Intent) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onCurrentMediaChanged: (Long?) -> Unit = {},
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
) {
    Box(modifier.fillMaxSize().background(Color.Black)) {
        val hidePrivate = LocalHidePrivate.current
        val initialPage = state.initialPage
        var currentMedia: MediaItem? = null
        if (initialPage != null && photos.itemCount > 0) {
            val pagerState = rememberPagerState(
                initialPage = initialPage.coerceAtMost(photos.itemCount - 1),
            ) {
                photos.itemCount
            }
            HorizontalPager(
                state = pagerState,
                key = photos.itemKey { it.id },
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                // Never draw a private photo while Veil is locked (pages loaded before the lock).
                val media = photos[page]?.takeUnless { it.hasPrivateTags && hidePrivate }
                if (media != null) {
                    val context = LocalPlatformContext.current
                    // The grid thumbnail shows right away while the full image loads, so the
                    // shared-element morph never starts from an empty box.
                    val model = remember(media.id, media.uri) {
                        ImageRequest.Builder(context)
                            .data(media.uri)
                            .placeholderMemoryCacheKey(thumbnailCacheKey(media.id))
                            .build()
                    }
                    ZoomableAsyncImage(
                        model = model,
                        contentDescription = media.name,
                        modifier = Modifier
                            .fillMaxSize()
                            .then(
                                if (page == pagerState.settledPage) {
                                    Modifier.sharedMediaElement(media.id)
                                } else {
                                    Modifier
                                },
                            ),
                        onClick = { onIntent(Intent.ToggleChrome) },
                    )
                }
            }
            currentMedia = photos.peekOrNull(pagerState.currentPage)
                ?.takeUnless { it.hasPrivateTags && hidePrivate }
        }
        // The picture on screen (null while loading): a sheet opened for another one is stale.
        val currentMediaId = currentMedia?.id
        val currentOnMediaChanged by rememberUpdatedState(onCurrentMediaChanged)
        LaunchedEffect(currentMediaId) { currentOnMediaChanged(currentMediaId) }
        ViewerChrome(
            visible = state.chromeVisible,
            media = currentMedia,
            onBack = onBack,
            onIntent = onIntent,
        )
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.navigationBarsIgnoringVisibility)
                .padding(bottom = BottomBarHeight),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun BoxScope.ViewerChrome(
    visible: Boolean,
    media: MediaItem?,
    onBack: () -> Unit,
    onIntent: (Intent) -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier.align(Alignment.TopCenter),
    ) {
        TopAppBar(
            title = { Text(media?.name.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.action_back),
                    )
                }
            },
            // Fixed insets (bars hiding don't resize it); horizontal too, for side nav bars and cutouts.
            windowInsets = WindowInsets.systemBarsIgnoringVisibility
                .union(WindowInsets.displayCutout)
                .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = ScrimColor,
                titleContentColor = Color.White,
                navigationIconContentColor = Color.White,
            ),
        )
    }
    AnimatedVisibility(
        visible = visible && media != null,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier.align(Alignment.BottomCenter),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(ScrimColor)
                .windowInsetsPadding(WindowInsets.navigationBarsIgnoringVisibility)
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            if (media != null) {
                // Spec §6.3 order: Favorite · Share · Tags · Details · Delete.
                val favoriteIcon =
                    if (media.isFavorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder
                val favoriteLabel =
                    if (media.isFavorite) R.string.viewer_unfavorite else R.string.viewer_favorite
                IconButton(onClick = { onIntent(Intent.ToggleFavorite(media)) }) {
                    Icon(
                        favoriteIcon,
                        contentDescription = stringResource(favoriteLabel),
                        tint = Color.White,
                    )
                }
                IconButton(onClick = { onIntent(Intent.ShareClicked(media)) }) {
                    Icon(
                        Icons.Outlined.Share,
                        contentDescription = stringResource(R.string.action_share),
                        tint = Color.White,
                    )
                }
                IconButton(onClick = { onIntent(Intent.TagsClicked(media)) }) {
                    Icon(
                        Icons.Outlined.LocalOffer,
                        contentDescription = stringResource(R.string.viewer_tags),
                        tint = Color.White,
                    )
                }
                IconButton(onClick = { onIntent(Intent.DetailsClicked(media)) }) {
                    Icon(
                        Icons.Outlined.Info,
                        contentDescription = stringResource(R.string.viewer_details),
                        tint = Color.White,
                    )
                }
                IconButton(onClick = { onIntent(Intent.DeleteClicked(media)) }) {
                    Icon(
                        Icons.Outlined.Delete,
                        contentDescription = stringResource(R.string.viewer_delete),
                        tint = Color.White,
                    )
                }
            }
        }
    }
}

/** White system-bar icons over the black viewer; bars hide with the chrome and come back on leave. */
@Composable
private fun ImmersiveSystemBars(visible: Boolean) {
    val window = LocalActivity.current?.window ?: return
    val view = LocalView.current
    val lightBars by rememberUpdatedState(MaterialTheme.colorScheme.background.luminance() > 0.5f)
    val currentVisible by rememberUpdatedState(visible)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LifecycleStartEffect(window, view) {
        val controller = WindowCompat.getInsetsController(window, view)
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (currentVisible) {
            controller.show(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
        onStopOrDispose {
            controller.show(WindowInsetsCompat.Type.systemBars())
            controller.isAppearanceLightStatusBars = lightBars
            controller.isAppearanceLightNavigationBars = lightBars
        }
    }
    LaunchedEffect(window, view, visible) {
        // A tap on the closing viewer must not hide the bars again after onStop restored them.
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@LaunchedEffect
        val controller = WindowCompat.getInsetsController(window, view)
        if (visible) {
            controller.show(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
    }
}
