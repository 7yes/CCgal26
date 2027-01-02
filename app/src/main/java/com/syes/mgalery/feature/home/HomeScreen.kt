package com.syes.mgalery.feature.home

import androidx.activity.compose.LocalActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Photo
import androidx.compose.material.icons.outlined.PhotoAlbum
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syes.mgalery.R
import com.syes.mgalery.core.consent.rememberConsentLauncher
import com.syes.mgalery.core.mvi.CollectEffects
import com.syes.mgalery.core.permission.locationPermissionState
import com.syes.mgalery.core.permission.rememberLocationPermissionLauncher
import com.syes.mgalery.core.permission.rememberMediaPermissionLauncher
import com.syes.mgalery.core.privacy.rememberUnlockPrompt
import com.syes.mgalery.core.system.openAppSettings
import com.syes.mgalery.designsystem.component.FinishSecuringBanner
import com.syes.mgalery.designsystem.component.LocationAccessBanner
import com.syes.mgalery.designsystem.component.LockButton
import com.syes.mgalery.designsystem.component.NoAccessContent
import com.syes.mgalery.designsystem.component.OverflowMenu
import com.syes.mgalery.designsystem.component.PartialAccessBanner
import com.syes.mgalery.designsystem.component.StalledRestoresBanner
import com.syes.mgalery.designsystem.component.VaultProgressBanner
import com.syes.mgalery.domain.model.Album
import com.syes.mgalery.domain.model.MediaAccess
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.model.MediaTypeFilter
import com.syes.mgalery.feature.albums.AlbumsRoute
import com.syes.mgalery.feature.grid.GridRoute
import com.syes.mgalery.feature.home.HomeContract.Effect
import com.syes.mgalery.feature.home.HomeContract.Intent
import com.syes.mgalery.feature.home.HomeContract.State
import com.syes.mgalery.feature.search.SearchRoute

private enum class Tab(val icon: ImageVector, @StringRes val label: Int) {
    PHOTOS(Icons.Outlined.Photo, R.string.tab_photos),
    ALBUMS(Icons.Outlined.PhotoAlbum, R.string.tab_albums),
    SEARCH(Icons.Outlined.Search, R.string.tab_search),
}

@Composable
fun HomeRoute(
    onOpenPhoto: (Long, MediaTypeFilter) -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onOpenTagPicker: (List<Long>) -> Unit,
    onOpenSearchResult: (tagIds: List<Long>, mediaId: Long) -> Unit,
    onOpenBin: () -> Unit,
    onOpenTags: () -> Unit,
    onOpenSettings: () -> Unit,
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val requestPhotos = rememberMediaPermissionLauncher { permanentlyDenied ->
        viewModel.onIntent(Intent.PermissionResult(permanentlyDenied))
    }
    val activity = LocalActivity.current
    LifecycleResumeEffect(viewModel) {
        // The real permission state first: granting (or blocking) it in Settings shows here.
        val location = locationPermissionState(context, activity)
        viewModel.onIntent(Intent.LocationPermissionChecked(location.granted, location.blocked))
        viewModel.onIntent(Intent.Resumed)
        onPauseOrDispose { }
    }
    val unlock = rememberUnlockPrompt(stringResource(R.string.unlock_veil_title)) { result ->
        viewModel.onIntent(Intent.UnlockFinished(result))
    }
    val launchConsent = rememberConsentLauncher { granted ->
        viewModel.onIntent(Intent.OriginalsConsentResult(granted))
    }
    val requestLocation = rememberLocationPermissionLauncher { granted, blocked ->
        viewModel.onIntent(Intent.LocationPermissionResult(granted, blocked))
    }
    CollectEffects(viewModel.effects) { effect ->
        when (effect) {
            is Effect.LaunchConsent -> launchConsent(effect.request)
            Effect.RequestPhotosPermission -> requestPhotos()
            Effect.OpenAppSettings -> context.openAppSettings()
            Effect.RequestUnlock -> unlock()
            Effect.RequestLocationPermission -> requestLocation()
        }
    }
    HomeScreen(
        state = state,
        onIntent = viewModel::onIntent,
        onOpenPhoto = onOpenPhoto,
        onOpenAlbum = onOpenAlbum,
        onOpenTagPicker = onOpenTagPicker,
        onOpenSearchResult = onOpenSearchResult,
        onOpenBin = onOpenBin,
        onOpenTags = onOpenTags,
        onOpenSettings = onOpenSettings,
    )
}

/** Container for the Photos, Albums and Search tabs; each tab keeps its own scroll position. */
@Composable
fun HomeScreen(
    state: State,
    onIntent: (Intent) -> Unit,
    onOpenPhoto: (Long, MediaTypeFilter) -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onOpenTagPicker: (List<Long>) -> Unit,
    onOpenSearchResult: (tagIds: List<Long>, mediaId: Long) -> Unit,
    onOpenBin: () -> Unit,
    onOpenTags: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var tab by rememberSaveable { mutableStateOf(Tab.PHOTOS) }
    val tabStates = rememberSaveableStateHolder()
    val tabInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
    val hasAccess = state.access != null && state.access != MediaAccess.NONE
    Scaffold(
        modifier = modifier,
        bottomBar = {
            if (hasAccess) {
                NavigationBar {
                    Tab.entries.forEach { entry ->
                        NavigationBarItem(
                            selected = tab == entry,
                            onClick = { tab = entry },
                            icon = { Icon(entry.icon, contentDescription = null) },
                            label = { Text(stringResource(entry.label)) },
                        )
                    }
                }
            }
        },
        // Each tab's own top app bar handles the status bar.
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (val access = state.access) {
                // first resume pending
                null -> Unit

                MediaAccess.NONE -> NoAccessContent(
                    permanentlyDenied = state.permanentlyDenied,
                    onGrant = { onIntent(Intent.GrantAccessClicked) },
                )

                else -> {
                    // Both can show: stacked, the partial-access one on top.
                    val banner: @Composable () -> Unit = {
                        Column {
                            if (access == MediaAccess.PARTIAL) {
                                PartialAccessBanner(
                                    onAllowAll = { onIntent(Intent.GrantAccessClicked) },
                                    permanentlyDenied = state.permanentlyDenied,
                                )
                            }
                            if (state.securing > 0 || state.restoring > 0) {
                                VaultProgressBanner(state.securing, state.restoring)
                            }
                            if (state.locationWaiting > 0) {
                                LocationAccessBanner(
                                    count = state.locationWaiting,
                                    blocked = state.locationBlocked,
                                    onAllow = { onIntent(Intent.AllowLocationClicked) },
                                )
                            }
                            if (state.pendingOriginals > 0) {
                                FinishSecuringBanner(
                                    count = state.pendingOriginals,
                                    onFinish = { onIntent(Intent.FinishSecuringClicked) },
                                )
                            }
                            if (state.stalledRestores > 0) {
                                StalledRestoresBanner(
                                    count = state.stalledRestores,
                                    onRetry = { onIntent(Intent.RetryRestoresClicked) },
                                )
                            }
                        }
                    }
                    val menu: @Composable RowScope.() -> Unit = {
                        LockButton(
                            unlocked = state.unlocked,
                            revealedCount = state.revealedCount,
                            onClick = { onIntent(Intent.LockClicked) },
                        )
                        OverflowMenu(onOpenBin, onOpenTags, onOpenSettings)
                    }
                    tabStates.SaveableStateProvider(tab) {
                        when (tab) {
                            Tab.PHOTOS -> GridRoute(
                                filter = MediaFilter.All,
                                title = stringResource(R.string.tab_photos),
                                onOpenViewer = onOpenPhoto,
                                onOpenTagPicker = onOpenTagPicker,
                                actions = menu,
                                banner = banner,
                                contentWindowInsets = tabInsets,
                            )

                            Tab.ALBUMS -> AlbumsRoute(
                                onOpenAlbum = onOpenAlbum,
                                onOpenBin = onOpenBin,
                                actions = menu,
                                banner = banner,
                                contentWindowInsets = tabInsets,
                            )

                            Tab.SEARCH -> SearchRoute(
                                onOpenViewer = onOpenSearchResult,
                                actions = menu,
                                banner = banner,
                                contentWindowInsets = tabInsets,
                            )
                        }
                    }
                }
            }
        }
    }
}
