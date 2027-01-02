package com.syes.mgalery.feature.grid

import androidx.paging.PagingData
import androidx.paging.testing.asSnapshot
import app.cash.turbine.test
import com.syes.mgalery.core.share.MAX_SHARE_COUNT
import com.syes.mgalery.core.trash.TrashMessage
import com.syes.mgalery.core.vault.DeleteConfirm
import com.syes.mgalery.core.vault.VaultDeleter
import com.syes.mgalery.core.vault.VaultSharing
import com.syes.mgalery.data.vault.VaultShareResult
import com.syes.mgalery.domain.model.AppSettings
import com.syes.mgalery.domain.model.ConsentKind
import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.model.MediaType
import com.syes.mgalery.domain.model.MediaTypeFilter
import com.syes.mgalery.domain.model.ShareItem
import com.syes.mgalery.domain.repository.MediaRepository
import com.syes.mgalery.domain.testing.FakeConsentRequest
import com.syes.mgalery.domain.testing.FakeLockRepository
import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.testing.FakeRevealSelectionRepository
import com.syes.mgalery.domain.testing.FakeSettingsRepository
import com.syes.mgalery.domain.testing.FakeTagRepository
import com.syes.mgalery.domain.testing.FakeTrashRepository
import com.syes.mgalery.domain.testing.FakeVaultRepository
import com.syes.mgalery.domain.testing.mediaItem
import com.syes.mgalery.domain.testing.revealedTags
import com.syes.mgalery.domain.usecase.media.FilterVisible
import com.syes.mgalery.domain.usecase.media.GetShareItems
import com.syes.mgalery.domain.usecase.media.ObservePagedMedia
import com.syes.mgalery.domain.usecase.media.ToggleFavorite
import com.syes.mgalery.domain.usecase.privacy.ObserveLockState
import com.syes.mgalery.domain.usecase.privacy.ObserveRevealedTags
import com.syes.mgalery.domain.usecase.settings.ObserveAppSettings
import com.syes.mgalery.domain.usecase.settings.SetGridColumns
import com.syes.mgalery.domain.usecase.vault.DeleteVaultItems
import com.syes.mgalery.feature.grid.GridContract.Effect
import com.syes.mgalery.feature.grid.GridContract.Intent
import com.syes.mgalery.testing.FakeVaultShareGrants
import com.syes.mgalery.testing.MainDispatcherRule
import com.syes.mgalery.testing.trashActions
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class GridViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val settings = FakeSettingsRepository(AppSettings(gridColumns = 3))

    // Selections act on visible photos only: the photos the tests select exist.
    private val media = FakeMediaRepository().apply {
        items.value = (1L..5L).map { mediaItem(it) }
    }
    private val trash = FakeTrashRepository()
    private val clock = MutableClock(Instant.parse("2026-12-09T12:00:00Z"))
    private val lock = FakeLockRepository()
    private val selection = FakeRevealSelectionRepository()
    private val tags = FakeTagRepository()
    private val vault = FakeVaultRepository()
    private val shareGrants = FakeVaultShareGrants()
    private var vaultSharing = VaultSharing(shareGrants)

    private fun viewModel(
        mediaRepository: MediaRepository = media,
        revealed: ObserveRevealedTags = revealedTags(lock, selection, tags),
    ) = GridViewModel(
        MediaFilter.All,
        ObservePagedMedia(mediaRepository, revealed),
        ObserveAppSettings(settings),
        SetGridColumns(settings),
        ToggleFavorite(mediaRepository),
        GetShareItems(mediaRepository, revealed),
        trashActions(trash),
        VaultDeleter(DeleteVaultItems(vault)),
        vaultSharing,
        clock,
        ObserveLockState(lock),
        FilterVisible(mediaRepository, revealed),
    )

    private fun withVaultItem() {
        media.items.value = (1L..3L).map { mediaItem(it) } +
            mediaItem(-1, isVault = true)
    }

    @Test
    fun `the first share with a vault item asks and shares nothing yet`() = runTest {
        withVaultItem()
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(1L, -1L)))

        viewModel.effects.test {
            viewModel.onIntent(Intent.ShareSelected)
            expectNoEvents()
        }

        assertTrue(viewModel.state.value.confirmShare)
        assertTrue(shareGrants.calls.isEmpty())
        // The selection stays until the question is answered.
        assertEquals(setOf(1L, -1L), viewModel.state.value.selection)
    }

    @Test
    fun `confirming shares a mix, ordinary uris next to provider uris`() = runTest {
        withVaultItem()
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(1L, -1L)))
        viewModel.onIntent(Intent.ShareSelected)

        viewModel.effects.test {
            viewModel.onIntent(Intent.ShareConfirmed)
            assertEquals(
                Effect.Share(
                    listOf(
                        ShareItem(mediaItem(1).uri, "image/jpeg"),
                        ShareItem(FakeVaultShareGrants.uriOf(-1), "image/png"),
                    ),
                ),
                awaitItem(),
            )
        }

        assertEquals(listOf(listOf(-1L)), shareGrants.calls)
        assertFalse(viewModel.state.value.confirmShare)
        assertEquals(emptySet<Long>(), viewModel.state.value.selection)
    }

    @Test
    fun `the question is asked once per session, even across screens`() = runTest {
        withVaultItem()
        val first = viewModel()
        first.onIntent(Intent.SelectionChanged(setOf(-1L)))
        first.onIntent(Intent.ShareSelected)
        first.onIntent(Intent.ShareConfirmed)

        // Same session: the next share (here from a fresh grid) goes straight through.
        val second = viewModel()
        second.onIntent(Intent.SelectionChanged(setOf(-1L)))
        second.effects.test {
            second.onIntent(Intent.ShareSelected)
            assertTrue(awaitItem() is Effect.Share)
        }
        assertFalse(second.state.value.confirmShare)
    }

    @Test
    fun `a new session asks again`() = runTest {
        withVaultItem()
        val first = viewModel()
        first.onIntent(Intent.SelectionChanged(setOf(-1L)))
        first.onIntent(Intent.ShareSelected)
        first.onIntent(Intent.ShareConfirmed)

        // The process died: a new VaultSharing knows nothing.
        vaultSharing = VaultSharing(shareGrants)
        val again = viewModel()
        again.onIntent(Intent.SelectionChanged(setOf(-1L)))
        again.onIntent(Intent.ShareSelected)

        assertTrue(again.state.value.confirmShare)
    }

    @Test
    fun `locking Veil does not start a new session`() = runTest {
        withVaultItem()
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.SelectionChanged(setOf(-1L)))
            viewModel.onIntent(Intent.ShareSelected)
            viewModel.onIntent(Intent.ShareConfirmed)
            assertTrue(awaitItem() is Effect.Share)

            lock.set(LockState.UNLOCKED)
            lock.set(LockState.LOCKED)
            lock.set(LockState.UNLOCKED)
            viewModel.onIntent(Intent.SelectionChanged(setOf(-1L)))
            viewModel.onIntent(Intent.ShareSelected)
            assertTrue(awaitItem() is Effect.Share)
        }
    }

    @Test
    fun `dismissing the question shares nothing, grants nothing and keeps the selection`() =
        runTest {
            withVaultItem()
            val viewModel = viewModel()
            viewModel.onIntent(Intent.SelectionChanged(setOf(-1L)))
            viewModel.onIntent(Intent.ShareSelected)

            viewModel.effects.test {
                viewModel.onIntent(Intent.ShareDismissed)
                expectNoEvents()
            }

            assertFalse(viewModel.state.value.confirmShare)
            assertTrue(shareGrants.calls.isEmpty())
            assertEquals(setOf(-1L), viewModel.state.value.selection)
            // Still unanswered: the next share asks again.
            viewModel.onIntent(Intent.ShareSelected)
            assertTrue(viewModel.state.value.confirmShare)
        }

    @Test
    fun `confirming twice shares once`() = runTest {
        withVaultItem()
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(-1L)))
        viewModel.onIntent(Intent.ShareSelected)

        viewModel.onIntent(Intent.ShareConfirmed)
        viewModel.onIntent(Intent.ShareConfirmed)

        assertEquals(1, shareGrants.calls.size)
    }

    @Test
    fun `an ordinary selection never asks and never touches the vault`() = runTest {
        withVaultItem()
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(1L, 2L)))

        viewModel.effects.test {
            viewModel.onIntent(Intent.ShareSelected)
            assertTrue(awaitItem() is Effect.Share)
        }

        assertFalse(viewModel.state.value.confirmShare)
        assertTrue(shareGrants.calls.isEmpty())
    }

    @Test
    fun `a locked vault says so and shares nothing`() = runTest {
        withVaultItem()
        shareGrants.result = VaultShareResult.Locked
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(1L, -1L)))
        viewModel.onIntent(Intent.ShareSelected)

        viewModel.effects.test {
            viewModel.onIntent(Intent.ShareConfirmed)
            assertEquals(Effect.ShowMessage(TrashMessage.ShareLocked), awaitItem())
            expectNoEvents()
        }
    }

    @Test
    fun `an item that cannot be read fails the whole share with a message`() = runTest {
        withVaultItem()
        shareGrants.result = VaultShareResult.Failed
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(1L, -1L)))
        viewModel.onIntent(Intent.ShareSelected)

        viewModel.effects.test {
            viewModel.onIntent(Intent.ShareConfirmed)
            assertEquals(Effect.ShowMessage(TrashMessage.ShareFailed), awaitItem())
            expectNoEvents()
        }
        // Nothing was shared: the selection is back, to try again or trim.
        assertEquals(setOf(1L, -1L), viewModel.state.value.selection)
    }

    @Test
    fun `a locked vault while Veil is unlocked gives the selection back`() = runTest {
        withVaultItem()
        lock.set(LockState.UNLOCKED)
        shareGrants.result = VaultShareResult.Locked
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(-1L)))
        viewModel.onIntent(Intent.ShareSelected)

        viewModel.effects.test {
            viewModel.onIntent(Intent.ShareConfirmed)
            assertEquals(Effect.ShowMessage(TrashMessage.ShareLocked), awaitItem())
        }

        assertEquals(setOf(-1L), viewModel.state.value.selection)
    }

    @Test
    fun `a locked vault while Veil is locked leaves no selection behind`() = runTest {
        withVaultItem()
        lock.set(LockState.UNLOCKED)
        shareGrants.result = VaultShareResult.Locked
        val viewModel = viewModel()
        lock.set(LockState.LOCKED)
        viewModel.onIntent(Intent.SelectionChanged(setOf(-1L)))
        viewModel.onIntent(Intent.ShareSelected)

        viewModel.effects.test {
            viewModel.onIntent(Intent.ShareConfirmed)
            assertEquals(Effect.ShowMessage(TrashMessage.ShareLocked), awaitItem())
        }

        assertTrue(viewModel.state.value.selection.isEmpty())
    }

    @Test
    fun `a selection over the cap with a vault item says too many and never builds an intent`() =
        runTest {
            withVaultItem()
            val viewModel = viewModel()
            val ids = (1L..MAX_SHARE_COUNT.toLong()).toSet() + -1L
            viewModel.onIntent(Intent.SelectionChanged(ids))
            viewModel.onIntent(Intent.ShareSelected)

            viewModel.effects.test {
                viewModel.onIntent(Intent.ShareConfirmed)
                assertEquals(Effect.ShowMessage(TrashMessage.ShareTooMany), awaitItem())
                expectNoEvents()
            }

            assertTrue(shareGrants.calls.isEmpty())
            // Kept, to be trimmed.
            assertEquals(ids, viewModel.state.value.selection)
        }

    @Test
    fun `an unexpected failure of the grant is a message, not a crash`() = runTest {
        withVaultItem()
        shareGrants.failure = IllegalStateException("boom")
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(-1L)))
        viewModel.onIntent(Intent.ShareSelected)

        viewModel.effects.test {
            viewModel.onIntent(Intent.ShareConfirmed)
            assertEquals(Effect.ShowMessage(TrashMessage.ShareFailed), awaitItem())
        }
    }

    @Test
    fun `locking Veil closes the open question`() = runTest {
        withVaultItem()
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(-1L)))
        viewModel.onIntent(Intent.ShareSelected)
        assertTrue(viewModel.state.value.confirmShare)

        lock.set(LockState.UNLOCKED)
        lock.set(LockState.LOCKED)

        assertFalse(viewModel.state.value.confirmShare)
    }

    @Test
    fun `deleting a selection with a vault item asks first and runs nothing`() = runTest {
        withVaultItem()
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(2L, -1L)))

        viewModel.effects.test {
            viewModel.onIntent(Intent.DeleteSelected)
            expectNoEvents()
        }

        assertEquals(DeleteConfirm(ordinary = 1, vault = 1), viewModel.state.value.confirmDelete)
        assertTrue(vault.deleteCalls.isEmpty())
        assertEquals(setOf(2L, -1L), viewModel.state.value.selection)
    }

    @Test
    fun `dismissing the confirmation deletes nothing and keeps the selection`() = runTest {
        withVaultItem()
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(-1L)))
        viewModel.onIntent(Intent.DeleteSelected)

        viewModel.onIntent(Intent.DeleteDismissed)
        viewModel.onIntent(Intent.DeleteConfirmed)

        assertNull(viewModel.state.value.confirmDelete)
        assertTrue(vault.deleteCalls.isEmpty())
        assertEquals(setOf(-1L), viewModel.state.value.selection)
    }

    @Test
    fun `confirming a vault-only delete erases for good, never touches the bin`() = runTest {
        withVaultItem()
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(-1L)))
        viewModel.onIntent(Intent.DeleteSelected)

        viewModel.effects.test {
            viewModel.onIntent(Intent.DeleteConfirmed)
            assertEquals(Effect.ShowMessage(TrashMessage.VaultDeleted(1)), awaitItem())
            expectNoEvents()
        }

        assertEquals(listOf(listOf(-1L)), vault.deleteCalls)
        assertTrue(viewModel.state.value.selection.isEmpty())
        assertNull(viewModel.state.value.confirmDelete)
        assertTrue(trash.completed.isEmpty())
    }

    @Test
    fun `a double tap on confirm deletes once`() = runTest {
        withVaultItem()
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(-1L)))
        viewModel.onIntent(Intent.DeleteSelected)

        viewModel.onIntent(Intent.DeleteConfirmed)
        viewModel.onIntent(Intent.DeleteConfirmed)

        assertEquals(listOf(listOf(-1L)), vault.deleteCalls)
    }

    @Test
    fun `a mixed selection is split vault ones erased and ordinary ones sent to the bin`() =
        runTest {
            withVaultItem()
            val viewModel = viewModel()
            viewModel.onIntent(Intent.SelectionChanged(setOf(2L, 3L, -1L)))
            viewModel.onIntent(Intent.DeleteSelected)

            viewModel.effects.test {
                viewModel.onIntent(Intent.DeleteConfirmed)
                assertEquals(Effect.ShowMessage(TrashMessage.VaultDeleted(1)), awaitItem())
                assertEquals(
                    Effect.LaunchConsent(FakeConsentRequest(ConsentKind.TRASH, listOf(2L, 3L))),
                    awaitItem(),
                )
            }

            assertEquals(listOf(listOf(-1L)), vault.deleteCalls)
            // The vault id left the selection; the ordinary ones stay until the consent is answered.
            assertEquals(setOf(2L, 3L), viewModel.state.value.selection)
            viewModel.onIntent(Intent.ConsentResult(granted = true))
            assertTrue(viewModel.state.value.selection.isEmpty())
        }

    @Test
    fun `a declined bin consent keeps the ordinary selection after the vault part was erased`() =
        runTest {
            withVaultItem()
            val viewModel = viewModel()
            viewModel.onIntent(Intent.SelectionChanged(setOf(2L, -1L)))
            viewModel.onIntent(Intent.DeleteSelected)
            viewModel.onIntent(Intent.DeleteConfirmed)
            viewModel.onIntent(Intent.ConsentResult(granted = false))

            assertEquals(setOf(2L), viewModel.state.value.selection)
        }

    @Test
    fun `items still being secured are kept and said so`() = runTest {
        withVaultItem()
        vault.busyIds = setOf(-1L)
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(-1L)))
        viewModel.onIntent(Intent.DeleteSelected)

        viewModel.effects.test {
            viewModel.onIntent(Intent.DeleteConfirmed)
            assertEquals(
                Effect.ShowMessage(TrashMessage.VaultDeleted(deleted = 0, kept = 1)),
                awaitItem(),
            )
        }
    }

    @Test
    fun `a locked vault deletes nothing and says it failed`() = runTest {
        withVaultItem()
        vault.locked = true
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(-1L)))
        viewModel.onIntent(Intent.DeleteSelected)

        viewModel.effects.test {
            viewModel.onIntent(Intent.DeleteConfirmed)
            assertEquals(Effect.ShowMessage(TrashMessage.VaultDeleteFailed), awaitItem())
        }
    }

    @Test
    fun `a locked vault does not go on to the bin and keeps the whole selection`() = runTest {
        withVaultItem()
        vault.locked = true
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(2L, -1L)))
        viewModel.onIntent(Intent.DeleteSelected)

        viewModel.effects.test {
            viewModel.onIntent(Intent.DeleteConfirmed)
            assertEquals(Effect.ShowMessage(TrashMessage.VaultDeleteFailed), awaitItem())
            expectNoEvents()
        }

        assertEquals(setOf(2L, -1L), viewModel.state.value.selection)
        assertTrue(trash.completed.isEmpty())
    }

    @Test
    fun `a failed vault item does not go on to the bin and says what happened`() = runTest {
        withVaultItem()
        vault.failingIds = setOf(-1L)
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(2L, -1L)))
        viewModel.onIntent(Intent.DeleteSelected)

        viewModel.effects.test {
            viewModel.onIntent(Intent.DeleteConfirmed)
            assertEquals(
                Effect.ShowMessage(TrashMessage.VaultDeleted(deleted = 0, failed = 1)),
                awaitItem(),
            )
            expectNoEvents()
        }

        assertEquals(setOf(2L, -1L), viewModel.state.value.selection)
    }

    @Test
    fun `a selection changed while the vault part runs is not part of the bin request`() = runTest {
        withVaultItem()
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(2L, -1L)))
        viewModel.onIntent(Intent.DeleteSelected)
        vault.onDelete = { viewModel.onIntent(Intent.SelectionChanged(setOf(2L, 3L, -1L))) }

        viewModel.effects.test {
            viewModel.onIntent(Intent.DeleteConfirmed)
            awaitItem()
            assertEquals(
                Effect.LaunchConsent(FakeConsentRequest(ConsentKind.TRASH, listOf(2L))),
                awaitItem(),
            )
        }
    }

    @Test
    fun `nothing deleted and nothing refused shows no message`() = runTest {
        withVaultItem()
        vault.deleted += -1L
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(-1L)))
        viewModel.onIntent(Intent.DeleteSelected)

        viewModel.effects.test {
            viewModel.onIntent(Intent.DeleteConfirmed)
            expectNoEvents()
        }
    }

    @Test
    fun `locking Veil drops a pending vault delete question`() = runTest {
        withVaultItem()
        lock.set(LockState.UNLOCKED)
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(-1L)))
        viewModel.onIntent(Intent.DeleteSelected)

        lock.set(LockState.LOCKED)

        assertNull(viewModel.state.value.confirmDelete)
        assertTrue(viewModel.state.value.selection.isEmpty())
    }

    @Test
    fun `share and delete of normal items are unaffected by vault items elsewhere`() = runTest {
        withVaultItem()
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(1L)))
        viewModel.effects.test {
            viewModel.onIntent(Intent.ShareSelected)
            assertEquals(
                Effect.Share(listOf(ShareItem(media.items.value[0].uri, "image/jpeg"))),
                awaitItem(),
            )
            viewModel.onIntent(Intent.SelectionChanged(setOf(2L)))
            viewModel.onIntent(Intent.DeleteSelected)
            assertEquals(
                Effect.LaunchConsent(FakeConsentRequest(ConsentKind.TRASH, listOf(2L))),
                awaitItem(),
            )
        }
    }

    @Test
    fun `selection favorite and tags work on a vault item like on any row`() = runTest {
        withVaultItem()
        val viewModel = viewModel()
        viewModel.onIntent(Intent.PhotoClicked(-1))
        viewModel.effects.test {
            assertEquals(Effect.OpenViewer(-1, MediaTypeFilter.All), awaitItem())
            viewModel.onIntent(Intent.SelectionChanged(setOf(-1L)))
            assertEquals(true, viewModel.state.value.selecting)
            viewModel.onIntent(Intent.FavoriteSelected)
            assertTrue(media.items.value.single { it.id == -1L }.isFavorite)
            viewModel.onIntent(Intent.SelectionChanged(setOf(-1L)))
            viewModel.onIntent(Intent.TagSelected)
            assertEquals(Effect.OpenTagPicker(listOf(-1L)), awaitItem())
        }
    }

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
    fun `the type filter defaults to All and lists both types`() = runTest {
        media.items.value = listOf(mediaItem(1), mediaItem(2, type = MediaType.Video))
        val viewModel = viewModel()
        assertEquals(MediaTypeFilter.All, viewModel.state.value.type)
        assertEquals(setOf(1L, 2L), viewModel.photos.firstSnapshot().photoIds().toSet())
    }

    @Test
    fun `choosing Videos lists only videos and Photos only pictures`() = runTest {
        media.items.value = listOf(
            mediaItem(1),
            mediaItem(2, type = MediaType.Video),
            mediaItem(3),
        )
        val viewModel = viewModel()
        viewModel.onIntent(Intent.TypeSelected(MediaTypeFilter.Videos))
        assertEquals(MediaTypeFilter.Videos, viewModel.state.value.type)
        assertEquals(listOf(2L), viewModel.photos.firstSnapshot().photoIds())

        viewModel.onIntent(Intent.TypeSelected(MediaTypeFilter.Photos))
        assertEquals(setOf(1L, 3L), viewModel.photos.firstSnapshot().photoIds().toSet())
    }

    @Test
    fun `changing the type ends the selection`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(1L)))
        viewModel.onIntent(Intent.TypeSelected(MediaTypeFilter.Videos))
        assertTrue(viewModel.state.value.selection.isEmpty())
    }

    @Test
    fun `the viewer opens on the chosen type`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.TypeSelected(MediaTypeFilter.Videos))
        viewModel.effects.test {
            viewModel.onIntent(Intent.PhotoClicked(42))
            assertEquals(Effect.OpenViewer(42, MediaTypeFilter.Videos), awaitItem())
        }
    }

    @Test
    fun `photo click opens the viewer`() = runTest {
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.PhotoClicked(42))
            assertEquals(Effect.OpenViewer(42, MediaTypeFilter.All), awaitItem())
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
            assertEquals(
                Effect.Share(
                    listOf(
                        ShareItem(mediaItem(1).uri, "image/jpeg"),
                        ShareItem(mediaItem(3).uri, "image/jpeg"),
                    ),
                ),
                awaitItem(),
            )
        }
        assertTrue(viewModel.state.value.selection.isEmpty())
    }

    @Test
    fun `share carries each item's mime type`() = runTest {
        media.items.value = listOf(mediaItem(1), mediaItem(2, type = MediaType.Video))
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(1L, 2L)))

        viewModel.effects.test {
            viewModel.onIntent(Intent.ShareSelected)
            val share = awaitItem() as Effect.Share
            assertEquals(
                listOf("video/mp4", "image/jpeg").toSet(),
                share.items.map {
                    it.mimeType
                }.toSet(),
            )
        }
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
            assertEquals(
                Effect.Share(media.items.value.map { ShareItem(it.uri, it.mimeType) }),
                awaitItem(),
            )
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

    @Test
    fun `private photos join the grid only once Veil is unlocked`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        selection.state.value = setOf(ana.id)
        media.items.value = listOf(mediaItem(2), mediaItem(1))
        media.mediaTags[2] = setOf(ana.id)
        media.privateTagIds += ana.id
        val viewModel = viewModel()

        assertEquals(listOf(1L), viewModel.photos.firstSnapshot().photoIds())

        lock.set(LockState.UNLOCKED)
        assertEquals(listOf(2L, 1L), viewModel.photos.firstSnapshot().photoIds())
    }

    @Test
    fun `a lock ends the selection`() = runTest {
        lock.set(LockState.UNLOCKED)
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(1L, 2L)))

        lock.set(LockState.LOCKED)

        assertTrue(viewModel.state.value.selection.isEmpty())
    }

    @Test
    fun `a delete approved after a lock keeps the selection made since`() = runTest {
        lock.set(LockState.UNLOCKED)
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(1L)))

        viewModel.effects.test {
            viewModel.onIntent(Intent.DeleteSelected)
            awaitItem()
            lock.set(LockState.LOCKED)
            viewModel.onIntent(Intent.SelectionChanged(setOf(3L)))
            viewModel.onIntent(Intent.ConsentResult(granted = true))
            awaitItem() // "Moved to bin"
        }
        assertEquals(setOf(3L), viewModel.state.value.selection)
    }

    @Test
    fun `selection actions skip a photo hidden since it was selected`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        media.mediaTags[2] = setOf(ana.id)
        media.privateTagIds += ana.id
        val viewModel = viewModel()
        val stale = setOf(1L, 2L, 3L)

        viewModel.effects.test {
            viewModel.onIntent(Intent.SelectionChanged(stale))
            viewModel.onIntent(Intent.DeleteSelected)
            assertEquals(
                Effect.LaunchConsent(FakeConsentRequest(ConsentKind.TRASH, listOf(1L, 3L))),
                awaitItem(),
            )
            viewModel.onIntent(Intent.ConsentResult(granted = false))
            awaitItem() // "Cancelled"

            viewModel.onIntent(Intent.SelectionChanged(stale))
            viewModel.onIntent(Intent.TagSelected)
            assertEquals(Effect.OpenTagPicker(listOf(1L, 3L)), awaitItem())

            viewModel.onIntent(Intent.SelectionChanged(stale))
            viewModel.onIntent(Intent.ShareSelected)
            assertEquals(
                Effect.Share(
                    listOf(
                        ShareItem(mediaItem(1).uri, "image/jpeg"),
                        ShareItem(mediaItem(3).uri, "image/jpeg"),
                    ),
                ),
                awaitItem(),
            )

            viewModel.onIntent(Intent.SelectionChanged(stale))
            viewModel.onIntent(Intent.FavoriteSelected)
            expectNoEvents()
        }
        assertEquals(
            listOf(true, false, true),
            media.items.value.filter { it.id in stale }.map { it.isFavorite },
        )
    }

    @Test
    fun `a selection of hidden photos only opens nothing`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        media.mediaTags[2] = setOf(ana.id)
        media.privateTagIds += ana.id
        val viewModel = viewModel()

        viewModel.effects.test {
            viewModel.onIntent(Intent.SelectionChanged(setOf(2L)))
            viewModel.onIntent(Intent.TagSelected)
            viewModel.onIntent(Intent.SelectionChanged(setOf(2L)))
            viewModel.onIntent(Intent.DeleteSelected)
            expectNoEvents()
        }
    }

    // Static fake pages never complete the cached flow, hence take(1) (as in SearchViewModelTest).
    private suspend fun Flow<PagingData<TimelineItem>>.firstSnapshot() = take(1).asSnapshot()

    private fun List<TimelineItem>.photoIds() =
        filterIsInstance<TimelineItem.Photo>().map { it.media.id }

    private class MutableClock(var now: Instant) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this

        override fun instant(): Instant = now
    }
}
