package com.syes.mgalery.navigation

import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.syes.mgalery.core.privacy.PrivacyMode
import com.syes.mgalery.core.ui.AppMessage
import com.syes.mgalery.core.ui.AppMessageHost
import com.syes.mgalery.core.ui.LocalSharedTransitionScope
import com.syes.mgalery.designsystem.component.BackButton
import com.syes.mgalery.feature.bin.BinRoute
import com.syes.mgalery.feature.details.DetailsRoute
import com.syes.mgalery.feature.grid.GridRoute
import com.syes.mgalery.feature.home.HomeRoute
import com.syes.mgalery.feature.onboarding.OnboardingRoute
import com.syes.mgalery.feature.settings.SettingsRoute
import com.syes.mgalery.feature.tags.TagManagerRoute
import com.syes.mgalery.feature.tags.TagPickerRoute
import com.syes.mgalery.feature.viewer.ViewerRoute
import kotlinx.coroutines.flow.Flow

/**
 * Veil's single back stack: Onboarding (first run only) -> Home { Photos | Albums | Search } ->
 * Album -> Viewer -> Details or Tags sheet, plus Settings, the Recycle bin, the Tag manager and
 * the grid's Tag picker sheet. Each entry gets its own ViewModelStore, so assisted ViewModels are
 * keyed per destination. App-level messages ([AppMessageHost]) float above the bottom bars.
 */
@OptIn(ExperimentalSharedTransitionApi::class, ExperimentalMaterial3Api::class)
@Composable
fun VeilNavigation(onboardingDone: Boolean, messages: Flow<AppMessage>) {
    val backStack = rememberNavBackStack(if (onboardingDone) HomeKey else OnboardingKey)
    val bottomSheetStrategy = remember { BottomSheetSceneStrategy<NavKey>() }
    val darkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f
    // Only for NavDisplay: it calls this when there is an entry behind the current one. Screens
    // pop their own key instead, so a double tap can't pop two entries.
    val back: () -> Unit = { backStack.removeLastOrNull() }
    Box(Modifier.fillMaxSize()) {
        SharedTransitionLayout {
            CompositionLocalProvider(LocalSharedTransitionScope provides this) {
                NavDisplay(
                    backStack = backStack,
                    onBack = back,
                    entryDecorators = listOf(
                        rememberSaveableStateHolderNavEntryDecorator(),
                        rememberViewModelStoreNavEntryDecorator(),
                    ),
                    sceneStrategies = listOf(bottomSheetStrategy),
                    entryProvider = entryProvider {
                        entry<OnboardingKey> {
                            OnboardingRoute(
                                onFinished = {
                                    backStack.clear()
                                    backStack.add(HomeKey)
                                },
                            )
                        }
                        entry<HomeKey> {
                            val guard = rememberNavigationGuard(backStack, HomeKey)
                            HomeRoute(
                                onOpenPhoto = { mediaId, type ->
                                    guard {
                                        backStack.push(
                                            ViewerKey(AlbumRef.All, mediaId, type.toRef()),
                                        )
                                    }
                                },
                                onOpenAlbum = { album ->
                                    guard { backStack.push(AlbumKey(album.toRef())) }
                                },
                                onOpenTagPicker = { mediaIds ->
                                    guard { backStack.push(TagPickerKey(mediaIds)) }
                                },
                                onOpenSearchResult = { tagIds, mediaId ->
                                    val results = AlbumRef.Tagged(tagIds)
                                    guard { backStack.push(ViewerKey(results, mediaId)) }
                                },
                                onOpenBin = { guard { backStack.push(BinKey) } },
                                onOpenTags = { guard { backStack.push(TagsKey) } },
                                onOpenSettings = { guard { backStack.push(SettingsKey) } },
                            )
                        }
                        entry<AlbumKey> { key ->
                            val guard = rememberNavigationGuard(backStack, key)
                            GridRoute(
                                filter = key.album.toFilter(),
                                title = key.album.title(),
                                onOpenViewer = { mediaId, type ->
                                    guard {
                                        backStack.push(ViewerKey(key.album, mediaId, type.toRef()))
                                    }
                                },
                                onOpenTagPicker = { mediaIds ->
                                    guard { backStack.push(TagPickerKey(mediaIds)) }
                                },
                                navigationIcon = {
                                    BackButton(onClick = { backStack.popThrough(key) })
                                },
                            )
                        }
                        entry<ViewerKey> { key ->
                            val guard = rememberNavigationGuard(backStack, key)
                            ViewerRoute(
                                filter = key.album.toFilter(),
                                covered = backStack.lastOrNull() != key,
                                mediaId = key.mediaId,
                                type = key.type.toFilter(),
                                onBack = { backStack.popThrough(key) },
                                onOpenDetails = { mediaId ->
                                    guard { backStack.push(DetailsKey(mediaId)) }
                                },
                                onOpenTags = { mediaId ->
                                    guard { backStack.push(ViewerTagsKey(mediaId)) }
                                },
                                // The picture under an open sheet changed (e.g. untagged out of
                                // these search results): the sheet must not keep editing it.
                                onCurrentMediaChanged = { mediaId ->
                                    val top = backStack.lastOrNull()
                                    if (top != null && sheetIsStale(top, mediaId)) {
                                        backStack.popThrough(top)
                                    }
                                },
                            )
                        }
                        // The sheet sits over the black viewer, so status-bar icons stay light; the nav
                        // bar sits over the sheet surface, so it follows the theme.
                        entry<DetailsKey>(
                            metadata = BottomSheetSceneStrategy.bottomSheet(
                                ModalBottomSheetProperties(
                                    isAppearanceLightStatusBars = false,
                                    isAppearanceLightNavigationBars = !darkTheme,
                                ),
                            ),
                        ) { key ->
                            DetailsRoute(mediaId = key.mediaId, mode = PrivacyMode.VEIL)
                        }
                        // Over the grid: the bars follow the theme (the scrim only dims it).
                        entry<TagPickerKey>(
                            metadata = BottomSheetSceneStrategy.bottomSheet(
                                ModalBottomSheetProperties(
                                    isAppearanceLightStatusBars = !darkTheme,
                                    isAppearanceLightNavigationBars = !darkTheme,
                                ),
                            ),
                        ) { key ->
                            TagPickerRoute(
                                mediaIds = key.mediaIds,
                                mode = PrivacyMode.VEIL,
                                onClose = { backStack.popThrough(key) },
                            )
                        }
                        // Over the black viewer, like Details. Closing the viewer pops it too.
                        entry<ViewerTagsKey>(
                            metadata = BottomSheetSceneStrategy.bottomSheet(
                                ModalBottomSheetProperties(
                                    isAppearanceLightStatusBars = false,
                                    isAppearanceLightNavigationBars = !darkTheme,
                                ),
                            ),
                        ) { key ->
                            TagPickerRoute(
                                mediaIds = listOf(key.mediaId),
                                mode = PrivacyMode.VEIL,
                                onClose = { backStack.popThrough(key) },
                            )
                        }
                        entry<SettingsKey> {
                            SettingsRoute(onBack = { backStack.popThrough(SettingsKey) })
                        }
                        entry<BinKey> {
                            BinRoute(onBack = { backStack.popThrough(BinKey) })
                        }
                        entry<TagsKey> {
                            TagManagerRoute(onBack = { backStack.popThrough(TagsKey) })
                        }
                    },
                )
            }
        }
        AppMessageHost(
            messages = messages,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(bottom = AppMessageOffset),
        )
    }
}

/** Above Home's navigation bar and the viewer's action row. */
private val AppMessageOffset = 80.dp

/** Ignores a second tap that would push the same destination again during a transition. */
internal fun NavBackStack<NavKey>.push(key: NavKey) {
    if (lastOrNull() != key) add(key)
}

/** Removes [key] and every entry above it (e.g. a Details sheet opened from the viewer). */
internal fun NavBackStack<NavKey>.popThrough(key: NavKey) {
    val index = lastIndexOf(key)
    if (index >= 0) subList(index, size).clear()
}

/**
 * Whether [top] is a viewer sheet (Details or Tags) for another picture than the one the viewer
 * shows. Never while the viewer is still loading ([currentMediaId] null).
 */
internal fun sheetIsStale(top: NavKey?, currentMediaId: Long?): Boolean {
    if (currentMediaId == null) return false
    return when (top) {
        is ViewerTagsKey -> top.mediaId != currentMediaId
        is DetailsKey -> top.mediaId != currentMediaId
        else -> false
    }
}

/**
 * Runs navigation actions only while this entry is resumed (not during a transition or after a
 * pop) and still the top of the back stack (two buttons hit in the same frame push once).
 */
@Composable
internal fun rememberNavigationGuard(
    backStack: NavBackStack<NavKey>,
    key: NavKey,
): (() -> Unit) -> Unit {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    return remember(lifecycle, backStack, key) {
        { action ->
            val resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            if (resumed && backStack.lastOrNull() == key) action()
        }
    }
}
