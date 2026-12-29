package com.syes.mgalery.keys.browse

import androidx.paging.PagingData
import androidx.paging.testing.asSnapshot
import app.cash.turbine.test
import com.syes.mgalery.core.trash.TrashMessage
import com.syes.mgalery.core.vault.DeleteConfirm
import com.syes.mgalery.core.vault.VaultDeleter
import com.syes.mgalery.domain.model.AppSettings
import com.syes.mgalery.domain.model.ConsentKind
import com.syes.mgalery.domain.testing.FakeConsentRequest
import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.testing.FakeSettingsRepository
import com.syes.mgalery.domain.testing.FakeTagRepository
import com.syes.mgalery.domain.testing.FakeTrashRepository
import com.syes.mgalery.domain.testing.FakeVaultRepository
import com.syes.mgalery.domain.testing.mediaItem
import com.syes.mgalery.domain.usecase.media.ObservePrivateMedia
import com.syes.mgalery.domain.usecase.settings.ObserveAppSettings
import com.syes.mgalery.domain.usecase.settings.SetGridColumns
import com.syes.mgalery.domain.usecase.tag.ObserveTags
import com.syes.mgalery.domain.usecase.vault.DeleteVaultItems
import com.syes.mgalery.feature.grid.TimelineItem
import com.syes.mgalery.keys.browse.PrivateBrowserContract.Effect
import com.syes.mgalery.keys.browse.PrivateBrowserContract.Intent
import com.syes.mgalery.testing.MainDispatcherRule
import com.syes.mgalery.testing.trashActions
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PrivateBrowserViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val settings = FakeSettingsRepository(AppSettings(gridColumns = 3))
    private val tags = FakeTagRepository()
    private val ana = tags.add("Ana", isPrivate = true)
    private val house = tags.add("House", isPrivate = true)
    private val media = FakeMediaRepository().apply {
        items.value = listOf(mediaItem(4), mediaItem(3), mediaItem(2), mediaItem(1))
        mediaTags[4] = setOf(house.id)
        mediaTags[3] = setOf(ana.id, house.id)
        mediaTags[2] = setOf(ana.id)
        privateTagIds += setOf(ana.id, house.id)
    }

    private val trash = FakeTrashRepository()
    private val vault = FakeVaultRepository()

    private fun viewModel() = PrivateBrowserViewModel(
        ObserveTags(tags),
        ObservePrivateMedia(media),
        ObserveAppSettings(settings),
        SetGridColumns(settings),
        trashActions(trash),
        VaultDeleter(DeleteVaultItems(vault)),
    )

    @Test
    fun `chips list private tags only`() = runTest {
        tags.add("Beach")
        val state = viewModel().state.value

        assertEquals(listOf(ana, house, FakeTagRepository.PRIVATE_TAG), state.tags)
        assertNull(state.selectedTagId)
        assertEquals(3, state.columns)
    }

    @Test
    fun `all private lists every photo with a private tag`() = runTest {
        assertEquals(listOf(4L, 3L, 2L), viewModel().photos.firstSnapshot().photoIds())
    }

    @Test
    fun `one tag is inclusive of other private tags`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.TagSelected(house.id))

        assertEquals(house.id, viewModel.state.value.selectedTagId)
        assertEquals(listOf(4L, 3L), viewModel.photos.firstSnapshot().photoIds())
    }

    @Test
    fun `a deleted tag falls back to all private`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.TagSelected(house.id))

        tags.delete(house.id)

        assertNull(viewModel.state.value.selectedTagId)
    }

    @Test
    fun `a tap opens the viewer within the current chip`() = runTest {
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.TagSelected(ana.id))
            viewModel.onIntent(Intent.PhotoClicked(2))
            assertEquals(Effect.OpenViewer(ana.id, 2), awaitItem())
        }
    }

    // --- Selection and delete (Task 18)

    @Test
    fun `a tap toggles while selecting and opens the viewer otherwise`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(2L)))
        viewModel.onIntent(Intent.PhotoClicked(3))
        assertEquals(setOf(2L, 3L), viewModel.state.value.selection)
        viewModel.onIntent(Intent.PhotoClicked(2))
        viewModel.onIntent(Intent.PhotoClicked(3))
        assertTrue(viewModel.state.value.selection.isEmpty())
    }

    @Test
    fun `an ordinary selection goes to the bin without a question`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(2L, 3L)))

        viewModel.effects.test {
            viewModel.onIntent(Intent.DeleteSelected)
            assertEquals(
                Effect.LaunchConsent(FakeConsentRequest(ConsentKind.TRASH, listOf(2L, 3L))),
                awaitItem(),
            )
        }
        assertNull(viewModel.state.value.confirmDelete)
        assertTrue(vault.deleteCalls.isEmpty())
    }

    @Test
    fun `a selection with a vault item asks first and runs nothing`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(2L, -7L)))

        viewModel.effects.test {
            viewModel.onIntent(Intent.DeleteSelected)
            expectNoEvents()
        }

        assertEquals(DeleteConfirm(ordinary = 1, vault = 1), viewModel.state.value.confirmDelete)
        assertTrue(vault.deleteCalls.isEmpty())
        assertTrue(trash.completed.isEmpty())
    }

    @Test
    fun `confirming splits the selection vault erased ordinary to the bin`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(2L, -7L)))
        viewModel.onIntent(Intent.DeleteSelected)

        viewModel.effects.test {
            viewModel.onIntent(Intent.DeleteConfirmed)
            viewModel.onIntent(Intent.DeleteConfirmed)
            assertEquals(Effect.ShowMessage(TrashMessage.VaultDeleted(1)), awaitItem())
            assertEquals(
                Effect.LaunchConsent(FakeConsentRequest(ConsentKind.TRASH, listOf(2L))),
                awaitItem(),
            )
        }

        assertEquals(listOf(listOf(-7L)), vault.deleteCalls)
        assertEquals(setOf(2L), viewModel.state.value.selection)
        viewModel.onIntent(Intent.ConsentResult(granted = true))
        assertTrue(viewModel.state.value.selection.isEmpty())
    }

    @Test
    fun `a vault-only selection never reaches the bin`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(-7L, -8L)))
        viewModel.onIntent(Intent.DeleteSelected)

        viewModel.effects.test {
            viewModel.onIntent(Intent.DeleteConfirmed)
            assertEquals(Effect.ShowMessage(TrashMessage.VaultDeleted(2)), awaitItem())
            expectNoEvents()
        }

        assertTrue(viewModel.state.value.selection.isEmpty())
        assertTrue(trash.completed.isEmpty())
    }

    @Test
    fun `dismissing the question keeps the selection and deletes nothing`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(-7L)))
        viewModel.onIntent(Intent.DeleteSelected)

        viewModel.onIntent(Intent.DeleteDismissed)
        viewModel.onIntent(Intent.DeleteConfirmed)

        assertNull(viewModel.state.value.confirmDelete)
        assertEquals(setOf(-7L), viewModel.state.value.selection)
        assertTrue(vault.deleteCalls.isEmpty())
    }

    @Test
    fun `a locked vault does not go on to the bin and keeps the whole selection`() = runTest {
        vault.locked = true
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(2L, -7L)))
        viewModel.onIntent(Intent.DeleteSelected)

        viewModel.effects.test {
            viewModel.onIntent(Intent.DeleteConfirmed)
            assertEquals(Effect.ShowMessage(TrashMessage.VaultDeleteFailed), awaitItem())
            expectNoEvents()
        }

        assertEquals(setOf(2L, -7L), viewModel.state.value.selection)
        assertTrue(trash.completed.isEmpty())
    }

    @Test
    fun `a failed vault item does not go on to the bin`() = runTest {
        vault.failingIds = setOf(-7L)
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(2L, -7L)))
        viewModel.onIntent(Intent.DeleteSelected)

        viewModel.effects.test {
            viewModel.onIntent(Intent.DeleteConfirmed)
            assertEquals(
                Effect.ShowMessage(TrashMessage.VaultDeleted(deleted = 0, failed = 1)),
                awaitItem(),
            )
            expectNoEvents()
        }

        assertEquals(setOf(2L, -7L), viewModel.state.value.selection)
    }

    @Test
    fun `a selection changed while the vault part runs is not part of the bin request`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(2L, -7L)))
        viewModel.onIntent(Intent.DeleteSelected)
        vault.onDelete = { viewModel.onIntent(Intent.SelectionChanged(setOf(2L, 3L, -7L))) }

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
        vault.deleted += -7L
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(-7L)))
        viewModel.onIntent(Intent.DeleteSelected)

        viewModel.effects.test {
            viewModel.onIntent(Intent.DeleteConfirmed)
            expectNoEvents()
        }
    }

    @Test
    fun `picking another chip ends the selection`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(2L)))

        viewModel.onIntent(Intent.TagSelected(house.id))

        assertTrue(viewModel.state.value.selection.isEmpty())
    }

    // Static fake pages never complete the cached flow, hence take(1) (as in SearchViewModelTest).
    private suspend fun Flow<PagingData<TimelineItem>>.firstSnapshot() = take(1).asSnapshot()

    private fun List<TimelineItem>.photoIds() = map { (it as TimelineItem.Photo).media.id }
}
