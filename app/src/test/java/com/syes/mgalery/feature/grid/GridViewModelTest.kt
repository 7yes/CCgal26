package com.syes.mgalery.feature.grid

import app.cash.turbine.test
import com.syes.mgalery.core.share.MAX_SHARE_COUNT
import com.syes.mgalery.core.trash.TrashMessage
import com.syes.mgalery.domain.model.AppSettings
import com.syes.mgalery.domain.model.ConsentKind
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.repository.MediaRepository
import com.syes.mgalery.domain.testing.FakeConsentRequest
import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.testing.FakeSettingsRepository
import com.syes.mgalery.domain.testing.FakeTrashRepository
import com.syes.mgalery.domain.testing.mediaItem
import com.syes.mgalery.domain.testing.revealedTags
import com.syes.mgalery.domain.usecase.media.GetMediaUris
import com.syes.mgalery.domain.usecase.media.ObservePagedMedia
import com.syes.mgalery.domain.usecase.media.ToggleFavorite
import com.syes.mgalery.domain.usecase.settings.ObserveAppSettings
import com.syes.mgalery.domain.usecase.settings.SetGridColumns
import com.syes.mgalery.feature.grid.GridContract.Effect
import com.syes.mgalery.feature.grid.GridContract.Intent
import com.syes.mgalery.testing.MainDispatcherRule
import com.syes.mgalery.testing.trashActions
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class GridViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val settings = FakeSettingsRepository(AppSettings(gridColumns = 3))
    private val media = FakeMediaRepository()
    private val trash = FakeTrashRepository()
    private val clock = MutableClock(Instant.parse("2026-12-09T12:00:00Z"))

    private fun viewModel(mediaRepository: MediaRepository = media) = GridViewModel(
        MediaFilter.All,
        ObservePagedMedia(mediaRepository, revealedTags()),
        ObserveAppSettings(settings),
        SetGridColumns(settings),
        ToggleFavorite(mediaRepository),
        GetMediaUris(mediaRepository, revealedTags()),
        trashActions(trash),
        clock,
    )

    @Test
    fun `columns follow the saved setting`() = runTest {
        assertEquals(3, viewModel().state.value.columns)
    }

    @Test
    fun `pinch saves the clamped column count`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.ColumnsChanged(9))
        assertEquals(6, settings.state.value.gridColumns)
        assertEquals(6, viewModel.state.value.columns)
    }

    @Test
    fun `photo click opens the viewer`() = runTest {
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.PhotoClicked(42))
            assertEquals(Effect.OpenViewer(42), awaitItem())
        }
    }

    @Test
    fun `resuming on a new day refreshes the date headers`() = runTest {
        val viewModel = viewModel()
        clock.now = Instant.parse("2026-12-10T08:00:00Z")
        viewModel.effects.test {
            viewModel.onIntent(Intent.Resumed)
            assertEquals(Effect.RefreshPhotos, awaitItem())
        }
    }

    @Test
    fun `resuming on the same day keeps the headers`() = runTest {
        val viewModel = viewModel()
        clock.now = Instant.parse("2026-12-09T23:00:00Z")
        viewModel.effects.test {
            viewModel.onIntent(Intent.Resumed)
            expectNoEvents()
        }
    }

    @Test
    fun `while selecting, a tap toggles instead of opening`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(1L)))

        viewModel.effects.test {
            viewModel.onIntent(Intent.PhotoClicked(2))
            assertEquals(setOf(1L, 2L), viewModel.state.value.selection)
            viewModel.onIntent(Intent.PhotoClicked(1))
            assertEquals(setOf(2L), viewModel.state.value.selection)
            expectNoEvents()
        }
    }

    @Test
    fun `back clears the selection`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(1L, 2L)))

        viewModel.onIntent(Intent.ClearSelection)

        assertTrue(viewModel.state.value.selection.isEmpty())
    }

    @Test
    fun `share sends the selected pictures and ends the selection`() = runTest {
        media.items.value = listOf(mediaItem(1), mediaItem(2), mediaItem(3))
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(1L, 3L)))

        viewModel.effects.test {
            viewModel.onIntent(Intent.ShareSelected)
            assertEquals(Effect.Share(listOf(mediaItem(1).uri, mediaItem(3).uri)), awaitItem())
        }
        assertTrue(viewModel.state.value.selection.isEmpty())
    }

    @Test
    fun `favorite toggles the whole selection`() = runTest {
        media.items.value = listOf(mediaItem(1), mediaItem(2, isFavorite = true))
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(1L, 2L)))

        viewModel.onIntent(Intent.FavoriteSelected)

        assertEquals(listOf(true, true), media.items.value.map { it.isFavorite })
        assertTrue(viewModel.state.value.selection.isEmpty())
    }

    @Test
    fun `delete asks for consent, then offers undo`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(1L, 2L)))

        viewModel.effects.test {
            viewModel.onIntent(Intent.DeleteSelected)
            assertEquals(
                Effect.LaunchConsent(FakeConsentRequest(ConsentKind.TRASH, listOf(1L, 2L))),
                awaitItem(),
            )
            viewModel.onIntent(Intent.ConsentResult(granted = true))
            assertEquals(Effect.ShowMessage(TrashMessage.MovedToBin(listOf(1L, 2L))), awaitItem())
            viewModel.onIntent(Intent.UndoTrash(listOf(1L, 2L)))
            assertEquals(
                Effect.LaunchConsent(FakeConsentRequest(ConsentKind.RESTORE, listOf(1L, 2L))),
                awaitItem(),
            )
        }
        assertTrue(viewModel.state.value.selection.isEmpty())
    }

    @Test
    fun `a declined delete keeps the selection`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(1L)))

        viewModel.effects.test {
            viewModel.onIntent(Intent.DeleteSelected)
            awaitItem()
            viewModel.onIntent(Intent.ConsentResult(granted = false))
            assertEquals(Effect.ShowMessage(TrashMessage.Cancelled), awaitItem())
        }
        assertEquals(setOf(1L), viewModel.state.value.selection)
    }

    @Test
    fun `sharing more than the cap keeps the selection`() = runTest {
        media.items.value = (1L..MAX_SHARE_COUNT + 1L).map { mediaItem(it) }
        val all = media.items.value.map { it.id }.toSet()
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(all))

        viewModel.effects.test {
            viewModel.onIntent(Intent.ShareSelected)
            // The Route refuses it and says there are too many.
            assertEquals(Effect.Share(media.items.value.map { it.uri }), awaitItem())
        }
        assertEquals(all, viewModel.state.value.selection)
    }

    @Test
    fun `favorite tapped twice in a row toggles once`() = runTest {
        media.items.value = listOf(mediaItem(1), mediaItem(2))
        val toggling = CompletableDeferred<Unit>()
        val slowMedia = object : MediaRepository by media {
            override suspend fun toggleFavorites(mediaIds: List<Long>) {
                toggling.await()
                media.toggleFavorites(mediaIds)
            }
        }
        val viewModel = viewModel(slowMedia)
        viewModel.onIntent(Intent.SelectionChanged(setOf(1L, 2L)))

        viewModel.onIntent(Intent.FavoriteSelected)
        viewModel.onIntent(Intent.FavoriteSelected)
        toggling.complete(Unit)

        assertEquals(listOf(true, true), media.items.value.map { it.isFavorite })
        assertTrue(viewModel.state.value.selection.isEmpty())
    }

    @Test
    fun `delete tapped twice in a row asks for consent once`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(1L)))

        viewModel.effects.test {
            viewModel.onIntent(Intent.DeleteSelected)
            viewModel.onIntent(Intent.DeleteSelected)
            assertEquals(
                Effect.LaunchConsent(FakeConsentRequest(ConsentKind.TRASH, listOf(1L))),
                awaitItem(),
            )
            expectNoEvents()
        }
    }

    @Test
    fun `an approved delete ends the selection before the bin is updated`() = runTest {
        val completing = CompletableDeferred<Unit>()
        trash.onComplete = { completing.await() }
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(1L)))

        viewModel.effects.test {
            viewModel.onIntent(Intent.DeleteSelected)
            awaitItem()
            viewModel.onIntent(Intent.ConsentResult(granted = true))
            assertTrue(viewModel.state.value.selection.isEmpty())

            completing.complete(Unit)
            assertEquals(Effect.ShowMessage(TrashMessage.MovedToBin(listOf(1L))), awaitItem())
        }
    }

    @Test
    fun `an approved undo keeps a new selection`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(1L)))

        viewModel.effects.test {
            viewModel.onIntent(Intent.DeleteSelected)
            awaitItem()
            viewModel.onIntent(Intent.ConsentResult(granted = true))
            awaitItem() // "Moved to bin" with Undo
            viewModel.onIntent(Intent.SelectionChanged(setOf(5L)))
            viewModel.onIntent(Intent.UndoTrash(listOf(1L)))
            awaitItem()
            viewModel.onIntent(Intent.ConsentResult(granted = true))
            assertEquals(Effect.ShowMessage(TrashMessage.Restored(1)), awaitItem())
        }
        assertEquals(setOf(5L), viewModel.state.value.selection)
    }

    @Test
    fun `tag opens the picker for the selection and ends it`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(1L, 3L)))

        viewModel.effects.test {
            viewModel.onIntent(Intent.TagSelected)
            assertEquals(Effect.OpenTagPicker(listOf(1L, 3L)), awaitItem())
            viewModel.onIntent(Intent.TagSelected) // a double tap opens nothing more
            expectNoEvents()
        }
        assertTrue(viewModel.state.value.selection.isEmpty())
    }

    private class MutableClock(var now: Instant) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this

        override fun instant(): Instant = now
    }
}
