package com.syes.mgalery.feature.viewer

import androidx.paging.testing.asSnapshot
import app.cash.turbine.test
import com.syes.mgalery.core.trash.TrashMessage
import com.syes.mgalery.core.vault.VaultDeleter
import com.syes.mgalery.core.vault.VaultSharing
import com.syes.mgalery.data.vault.VaultShareResult
import com.syes.mgalery.domain.model.ConsentKind
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.model.MediaType
import com.syes.mgalery.domain.model.MediaTypeFilter
import com.syes.mgalery.domain.model.ShareItem
import com.syes.mgalery.domain.testing.FakeConsentRequest
import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.testing.FakeTrashRepository
import com.syes.mgalery.domain.testing.FakeVaultRepository
import com.syes.mgalery.domain.testing.mediaItem
import com.syes.mgalery.domain.testing.revealedTags
import com.syes.mgalery.domain.usecase.media.GetMediaPosition
import com.syes.mgalery.domain.usecase.media.ObservePagedMedia
import com.syes.mgalery.domain.usecase.media.ToggleFavorite
import com.syes.mgalery.domain.usecase.vault.DeleteVaultItems
import com.syes.mgalery.feature.viewer.ViewerContract.Effect
import com.syes.mgalery.feature.viewer.ViewerContract.Intent
import com.syes.mgalery.testing.FakeVaultShareGrants
import com.syes.mgalery.testing.MainDispatcherRule
import com.syes.mgalery.testing.trashActions
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ViewerViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val media = FakeMediaRepository().apply {
        items.value = listOf(
            mediaItem(3, takenAt = 300),
            mediaItem(2, takenAt = 200),
            mediaItem(1, takenAt = 100),
        )
    }

    private val trash = FakeTrashRepository()
    private val vault = FakeVaultRepository()
    private val shareGrants = FakeVaultShareGrants()
    private val vaultSharing = VaultSharing(shareGrants)

    private fun viewModel(mediaId: Long, type: MediaTypeFilter = MediaTypeFilter.All) =
        ViewerViewModel(
            MediaFilter.All,
            mediaId,
            type,
            ObservePagedMedia(media, revealedTags()),
            GetMediaPosition(media, revealedTags()),
            ToggleFavorite(media),
            trashActions(trash),
            VaultDeleter(DeleteVaultItems(vault)),
            vaultSharing,
        )

    @Test
    fun `opens at the picture's position`() = runTest {
        assertEquals(1, viewModel(2).state.value.initialPage)
    }

    @Test
    fun `the position and the pages follow the type filter`() = runTest {
        media.items.value = listOf(
            mediaItem(3, takenAt = 300),
            mediaItem(2, takenAt = 200, type = MediaType.Video),
            mediaItem(1, takenAt = 100, type = MediaType.Video),
        )
        // Among the videos only, 1 sits at position 1 (it would be 2 in the unfiltered list).
        val viewModel = viewModel(1, MediaTypeFilter.Videos)
        assertEquals(1, viewModel.state.value.initialPage)
        assertEquals(listOf(2L, 1L), viewModel.photos.take(1).asSnapshot().map { it.id })
    }

    @Test
    fun `closes when the picture is not of the filtered type`() = runTest {
        media.items.value = listOf(mediaItem(1), mediaItem(2, type = MediaType.Video))
        viewModel(1, MediaTypeFilter.Videos).effects.test {
            assertEquals(Effect.Close, awaitItem())
        }
    }

    @Test
    fun `closes when the picture is gone`() = runTest {
        viewModel(99).effects.test {
            assertEquals(Effect.Close, awaitItem())
        }
    }

    @Test
    fun `tap toggles the chrome`() = runTest {
        val viewModel = viewModel(2)
        viewModel.onIntent(Intent.ToggleChrome)
        assertFalse(viewModel.state.value.chromeVisible)
    }

    @Test
    fun `favorite toggles the current picture`() = runTest {
        val viewModel = viewModel(2)
        viewModel.onIntent(Intent.ToggleFavorite(media.items.value[1]))
        assertTrue(media.items.value[1].isFavorite)
    }

    @Test
    fun `details opens the sheet for the current picture`() = runTest {
        val viewModel = viewModel(2)
        viewModel.effects.test {
            viewModel.onIntent(Intent.DetailsClicked(media.items.value[1]))
            assertEquals(Effect.OpenDetails(2), awaitItem())
        }
    }

    @Test
    fun `an emptied list closes the viewer`() = runTest {
        val viewModel = viewModel(2)
        viewModel.effects.test {
            viewModel.onIntent(Intent.ListEmptied)
            assertEquals(Effect.Close, awaitItem())
        }
    }

    @Test
    fun `share sends the current picture`() = runTest {
        val viewModel = viewModel(2)
        viewModel.effects.test {
            viewModel.onIntent(Intent.ShareClicked(media.items.value[1]))
            val item = media.items.value[1]
            assertEquals(Effect.Share(listOf(ShareItem(item.uri, item.mimeType))), awaitItem())
        }
    }

    @Test
    fun `share sends a video with its own mime type`() = runTest {
        media.items.value = listOf(mediaItem(1, type = MediaType.Video))
        val viewModel = viewModel(1)
        viewModel.effects.test {
            viewModel.onIntent(Intent.ShareClicked(media.items.value[0]))
            assertEquals(
                Effect.Share(listOf(ShareItem(media.items.value[0].uri, "video/mp4"))),
                awaitItem(),
            )
        }
    }

    @Test
    fun `delete moves the picture to the bin with undo`() = runTest {
        val viewModel = viewModel(2)
        viewModel.effects.test {
            viewModel.onIntent(Intent.DeleteClicked(media.items.value[1]))
            assertEquals(
                Effect.LaunchConsent(FakeConsentRequest(ConsentKind.TRASH, listOf(2L))),
                awaitItem(),
            )
            viewModel.onIntent(Intent.ConsentResult(granted = true))
            assertEquals(Effect.ShowMessage(TrashMessage.MovedToBin(listOf(2L))), awaitItem())
            viewModel.onIntent(Intent.UndoTrash(listOf(2L)))
            assertEquals(
                Effect.LaunchConsent(FakeConsentRequest(ConsentKind.RESTORE, listOf(2L))),
                awaitItem(),
            )
        }
    }

    @Test
    fun `a declined delete says Cancelled`() = runTest {
        val viewModel = viewModel(2)
        viewModel.effects.test {
            viewModel.onIntent(Intent.DeleteClicked(media.items.value[1]))
            awaitItem()
            viewModel.onIntent(Intent.ConsentResult(granted = false))
            assertEquals(Effect.ShowMessage(TrashMessage.Cancelled), awaitItem())
        }
    }

    @Test
    fun `share of a vault item asks first and grants nothing yet`() = runTest {
        val vaultItem = mediaItem(-1, isVault = true)
        media.items.value = listOf(vaultItem)
        val viewModel = viewModel(-1)
        viewModel.effects.test {
            viewModel.onIntent(Intent.ShareClicked(vaultItem))
            expectNoEvents()
        }

        assertEquals(
            ShareItem(vaultItem.uri, vaultItem.mimeType),
            viewModel.state.value.confirmShare,
        )
        assertTrue(shareGrants.calls.isEmpty())
    }

    @Test
    fun `confirming shares the vault item through the provider`() = runTest {
        val vaultItem = mediaItem(-1, isVault = true)
        media.items.value = listOf(vaultItem)
        val viewModel = viewModel(-1)
        viewModel.onIntent(Intent.ShareClicked(vaultItem))

        viewModel.effects.test {
            viewModel.onIntent(Intent.VaultShareConfirmed)
            assertEquals(
                Effect.Share(listOf(ShareItem(FakeVaultShareGrants.uriOf(-1), "image/png"))),
                awaitItem(),
            )
        }

        assertEquals(listOf(listOf(-1L)), shareGrants.calls)
        assertEquals(null, viewModel.state.value.confirmShare)
    }

    @Test
    fun `after the first yes a vault item shares at once`() = runTest {
        val vaultItem = mediaItem(-1, isVault = true)
        media.items.value = listOf(vaultItem)
        val viewModel = viewModel(-1)
        viewModel.effects.test {
            viewModel.onIntent(Intent.ShareClicked(vaultItem))
            viewModel.onIntent(Intent.VaultShareConfirmed)
            assertTrue(awaitItem() is Effect.Share)

            viewModel.onIntent(Intent.ShareClicked(vaultItem))
            assertTrue(awaitItem() is Effect.Share)
        }
        assertEquals(null, viewModel.state.value.confirmShare)
    }

    @Test
    fun `dismissing the question shares nothing`() = runTest {
        val vaultItem = mediaItem(-1, isVault = true)
        media.items.value = listOf(vaultItem)
        val viewModel = viewModel(-1)
        viewModel.onIntent(Intent.ShareClicked(vaultItem))

        viewModel.effects.test {
            viewModel.onIntent(Intent.VaultShareDismissed)
            expectNoEvents()
        }

        assertEquals(null, viewModel.state.value.confirmShare)
        assertTrue(shareGrants.calls.isEmpty())
    }

    @Test
    fun `a locked vault says so instead of sharing`() = runTest {
        val vaultItem = mediaItem(-1, isVault = true)
        media.items.value = listOf(vaultItem)
        shareGrants.result = VaultShareResult.Locked
        val viewModel = viewModel(-1)
        viewModel.onIntent(Intent.ShareClicked(vaultItem))

        viewModel.effects.test {
            viewModel.onIntent(Intent.VaultShareConfirmed)
            assertEquals(Effect.ShowMessage(TrashMessage.ShareLocked), awaitItem())
            expectNoEvents()
        }
    }

    @Test
    fun `an unreadable vault item says so instead of sharing`() = runTest {
        val vaultItem = mediaItem(-1, isVault = true)
        media.items.value = listOf(vaultItem)
        shareGrants.result = VaultShareResult.Failed
        val viewModel = viewModel(-1)
        viewModel.onIntent(Intent.ShareClicked(vaultItem))

        viewModel.effects.test {
            viewModel.onIntent(Intent.VaultShareConfirmed)
            assertEquals(Effect.ShowMessage(TrashMessage.ShareFailed), awaitItem())
        }
    }

    @Test
    fun `an ordinary picture never asks and never touches the vault`() = runTest {
        val viewModel = viewModel(2)
        viewModel.effects.test {
            viewModel.onIntent(Intent.ShareClicked(media.items.value[1]))
            assertTrue(awaitItem() is Effect.Share)
        }
        assertTrue(shareGrants.calls.isEmpty())
    }

    @Test
    fun `delete of a vault item asks first and never reaches the trash`() = runTest {
        val item = mediaItem(-1, isVault = true)
        media.items.value = listOf(item)
        val viewModel = viewModel(-1)
        viewModel.effects.test {
            viewModel.onIntent(Intent.DeleteClicked(item))
            expectNoEvents()
        }
        assertEquals(-1L, viewModel.state.value.confirmDeleteId)
        assertTrue(vault.deleteCalls.isEmpty())
        assertTrue(trash.completed.isEmpty())
    }

    @Test
    fun `dismissing the question deletes nothing`() = runTest {
        val item = mediaItem(-1, isVault = true)
        media.items.value = listOf(item)
        val viewModel = viewModel(-1)
        viewModel.onIntent(Intent.DeleteClicked(item))

        viewModel.onIntent(Intent.VaultDeleteDismissed)
        viewModel.onIntent(Intent.VaultDeleteConfirmed)

        assertEquals(null, viewModel.state.value.confirmDeleteId)
        assertTrue(vault.deleteCalls.isEmpty())
    }

    @Test
    fun `confirming erases the item for good once and says so`() = runTest {
        val item = mediaItem(-1, isVault = true)
        media.items.value = listOf(item)
        val viewModel = viewModel(-1)
        viewModel.onIntent(Intent.DeleteClicked(item))

        viewModel.effects.test {
            viewModel.onIntent(Intent.VaultDeleteConfirmed)
            viewModel.onIntent(Intent.VaultDeleteConfirmed)
            assertEquals(Effect.ShowMessage(TrashMessage.VaultDeleted(1)), awaitItem())
            expectNoEvents()
        }

        assertEquals(listOf(listOf(-1L)), vault.deleteCalls)
        assertEquals(null, viewModel.state.value.confirmDeleteId)
    }

    @Test
    fun `an item still being secured is kept and the viewer says so`() = runTest {
        val item = mediaItem(-1, isVault = true)
        media.items.value = listOf(item)
        vault.busyIds = setOf(-1L)
        val viewModel = viewModel(-1)
        viewModel.onIntent(Intent.DeleteClicked(item))

        viewModel.effects.test {
            viewModel.onIntent(Intent.VaultDeleteConfirmed)
            assertEquals(
                Effect.ShowMessage(TrashMessage.VaultDeleted(deleted = 0, kept = 1)),
                awaitItem(),
            )
        }
    }

    @Test
    fun `a failed delete is reported and an already deleted one is silent`() = runTest {
        val item = mediaItem(-1, isVault = true)
        media.items.value = listOf(item)
        vault.failingIds = setOf(-1L)
        val viewModel = viewModel(-1)
        viewModel.onIntent(Intent.DeleteClicked(item))
        viewModel.effects.test {
            viewModel.onIntent(Intent.VaultDeleteConfirmed)
            assertEquals(
                Effect.ShowMessage(TrashMessage.VaultDeleted(deleted = 0, failed = 1)),
                awaitItem(),
            )
            vault.failingIds = emptySet()
            vault.deleted += -1L
            viewModel.onIntent(Intent.DeleteClicked(item))
            viewModel.onIntent(Intent.VaultDeleteConfirmed)
            expectNoEvents()
        }
    }

    @Test
    fun `an ordinary delete still goes to the bin without a question`() = runTest {
        val viewModel = viewModel(2)
        viewModel.effects.test {
            viewModel.onIntent(Intent.DeleteClicked(media.items.value[1]))
            assertEquals(
                Effect.LaunchConsent(FakeConsentRequest(ConsentKind.TRASH, listOf(2L))),
                awaitItem(),
            )
        }
        assertEquals(null, viewModel.state.value.confirmDeleteId)
    }

    @Test
    fun `favorite details and tags work on a vault item`() = runTest {
        val vault = mediaItem(-1, isVault = true)
        media.items.value = listOf(vault)
        val viewModel = viewModel(-1)
        viewModel.effects.test {
            viewModel.onIntent(Intent.ToggleFavorite(vault))
            assertTrue(media.items.value.single().isFavorite)
            viewModel.onIntent(Intent.DetailsClicked(vault))
            assertEquals(Effect.OpenDetails(-1), awaitItem())
            viewModel.onIntent(Intent.TagsClicked(vault))
            assertEquals(Effect.OpenTags(-1), awaitItem())
        }
    }

    @Test
    fun `tags opens the picker for the current picture`() = runTest {
        val viewModel = viewModel(2)
        viewModel.effects.test {
            viewModel.onIntent(Intent.TagsClicked(media.items.value[1]))
            assertEquals(Effect.OpenTags(2), awaitItem())
        }
    }
}
