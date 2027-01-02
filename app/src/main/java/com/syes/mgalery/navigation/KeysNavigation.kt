package com.syes.mgalery.navigation

import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.luminance
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.syes.mgalery.core.privacy.PrivacyMode
import com.syes.mgalery.core.ui.LocalSharedTransitionScope
import com.syes.mgalery.feature.details.DetailsRoute
import com.syes.mgalery.feature.tags.TagPickerRoute
import com.syes.mgalery.feature.viewer.ViewerRoute
import com.syes.mgalery.keys.KeysHome
import kotlinx.serialization.Serializable

@Serializable
data object KeysHomeKey : NavKey

/**
 * Veil Keys' back stack (spec §6.2): KeysHome → Viewer (inclusive private browse) → Details or
 * Tags sheet, all in [PrivacyMode.KEYS]. Composed only while the gate is open, so a relock starts
 * over from the first tab.
 */
@OptIn(ExperimentalSharedTransitionApi::class, ExperimentalMaterial3Api::class)
@Composable
fun KeysNavigation() {
    val backStack = rememberNavBackStack(KeysHomeKey)
    val bottomSheetStrategy = remember { BottomSheetSceneStrategy<NavKey>() }
    val darkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f
    // Over the black viewer: light status-bar icons; the nav bar sits over the sheet surface.
    val overViewer = BottomSheetSceneStrategy.bottomSheet(
        ModalBottomSheetProperties(
            isAppearanceLightStatusBars = false,
            isAppearanceLightNavigationBars = !darkTheme,
        ),
    )
    SharedTransitionLayout {
        CompositionLocalProvider(LocalSharedTransitionScope provides this) {
            NavDisplay(
                backStack = backStack,
                onBack = { backStack.removeLastOrNull() },
                entryDecorators = listOf(
                    rememberSaveableStateHolderNavEntryDecorator(),
                    rememberViewModelStoreNavEntryDecorator(),
                ),
                sceneStrategies = listOf(bottomSheetStrategy),
                entryProvider = entryProvider {
                    entry<KeysHomeKey> {
                        val guard = rememberNavigationGuard(backStack, KeysHomeKey)
                        KeysHome(
                            onOpenPhoto = { tagId, mediaId ->
                                val album = AlbumRef.Private(tagId)
                                guard { backStack.push(ViewerKey(album, mediaId)) }
                            },
                        )
                    }
                    entry<ViewerKey> { key ->
                        val guard = rememberNavigationGuard(backStack, key)
                        ViewerRoute(
                            filter = key.album.toFilter(),
                            covered = backStack.lastOrNull() != key,
                            mediaId = key.mediaId,
                            onBack = { backStack.popThrough(key) },
                            onOpenDetails = { mediaId ->
                                guard { backStack.push(DetailsKey(mediaId)) }
                            },
                            onOpenTags = { mediaId ->
                                guard { backStack.push(ViewerTagsKey(mediaId)) }
                            },
                            onCurrentMediaChanged = { mediaId ->
                                val top = backStack.lastOrNull()
                                if (top != null && sheetIsStale(top, mediaId)) {
                                    backStack.popThrough(top)
                                }
                            },
                        )
                    }
                    entry<DetailsKey>(metadata = overViewer) { key ->
                        DetailsRoute(mediaId = key.mediaId, mode = PrivacyMode.KEYS)
                    }
                    entry<ViewerTagsKey>(metadata = overViewer) { key ->
                        TagPickerRoute(
                            mediaIds = listOf(key.mediaId),
                            mode = PrivacyMode.KEYS,
                            onClose = { backStack.popThrough(key) },
                        )
                    }
                },
            )
        }
    }
}
