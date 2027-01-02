package com.syes.mgalery.keys.manage

import com.syes.mgalery.domain.model.TagNameError
import com.syes.mgalery.domain.model.TagWithCount
import com.syes.mgalery.domain.testing.FakeRevealSelectionRepository
import com.syes.mgalery.domain.testing.FakeTagRepository
import com.syes.mgalery.domain.testing.FakeVaultRepository
import com.syes.mgalery.domain.usecase.tag.CreateTag
import com.syes.mgalery.domain.usecase.tag.DeleteTag
import com.syes.mgalery.domain.usecase.tag.ObservePrivateTagsWithCounts
import com.syes.mgalery.domain.usecase.tag.RenameTag
import com.syes.mgalery.domain.usecase.vault.VaultCoordinator
import com.syes.mgalery.keys.manage.PrivateTagsContract.Dialog
import com.syes.mgalery.keys.manage.PrivateTagsContract.Intent
import com.syes.mgalery.testing.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PrivateTagsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val tags = FakeTagRepository()
    private val selection = FakeRevealSelectionRepository()
    private val vault = FakeVaultRepository()
    private val coordinator = VaultCoordinator(vault, tags)

    private fun viewModel() = PrivateTagsViewModel(
        ObservePrivateTagsWithCounts(tags),
        CreateTag(tags, selection),
        RenameTag(tags),
        DeleteTag(tags, selection, coordinator),
        coordinator,
    )

    @Test
    fun `lists private tags with their counts`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        tags.add("Beach")
        tags.assign(listOf(1, 2), listOf(ana.id))

        assertEquals(
            listOf(TagWithCount(ana, 2), TagWithCount(FakeTagRepository.PRIVATE_TAG, 0)),
            viewModel().state.value.tags,
        )
    }

    @Test
    fun `create saves a private tag and closes the dialog`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.CreateClicked)
        viewModel.onIntent(Intent.NameChanged(" House "))
        viewModel.onIntent(Intent.NameConfirmed)

        assertNull(viewModel.state.value.dialog)
        assertTrue(tags.tagsState.value.single { it.name == "House" }.isPrivate)
    }

    @Test
    fun `a taken name keeps the dialog with an inline error until the text changes`() = runTest {
        tags.add("Beach")
        val viewModel = viewModel()
        viewModel.onIntent(Intent.CreateClicked)
        viewModel.onIntent(Intent.NameChanged("beach"))
        viewModel.onIntent(Intent.NameConfirmed)

        assertEquals(Dialog.Create("beach", TagNameError.DUPLICATE), viewModel.state.value.dialog)

        viewModel.onIntent(Intent.NameChanged("beach 2"))
        assertEquals(Dialog.Create("beach 2"), viewModel.state.value.dialog)
    }

    @Test
    fun `rename saves the new name`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        val viewModel = viewModel()
        viewModel.onIntent(Intent.RenameClicked(ana))
        viewModel.onIntent(Intent.NameChanged("Ana M"))
        viewModel.onIntent(Intent.NameConfirmed)

        assertNull(viewModel.state.value.dialog)
        assertEquals("Ana M", tags.tagsState.value.single { it.id == ana.id }.name)
    }

    @Test
    fun `the built-in Private tag offers neither rename nor delete`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.RenameClicked(FakeTagRepository.PRIVATE_TAG))
        viewModel.onIntent(Intent.DeleteClicked(TagWithCount(FakeTagRepository.PRIVATE_TAG, 0)))

        assertNull(viewModel.state.value.dialog)
    }

    @Test
    fun `delete confirms, then removes the tag and its switch`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        selection.state.value = setOf(ana.id)
        val viewModel = viewModel()

        viewModel.onIntent(Intent.DeleteClicked(TagWithCount(ana, 3)))
        assertEquals(Dialog.Delete(ana, 3, restoredFromVault = 0), viewModel.state.value.dialog)
        viewModel.onIntent(Intent.DeleteConfirmed)

        assertNull(viewModel.state.value.dialog)
        assertFalse(ana in tags.tagsState.value)
        assertEquals(emptySet<Long>(), selection.state.value)
    }

    @Test
    fun `the delete confirmation says how many encrypted items leave the vault`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        vault.restoredByTag[ana.id] = 4
        val viewModel = viewModel()

        viewModel.onIntent(Intent.DeleteClicked(TagWithCount(ana, 6)))

        assertEquals(Dialog.Delete(ana, 6, restoredFromVault = 4), viewModel.state.value.dialog)
    }

    @Test
    fun `a late count never lands in another dialog`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        val house = tags.add("House", isPrivate = true)
        val release = CompletableDeferred<Unit>()
        vault.restoredByTag[ana.id] = 4
        val slow = object : com.syes.mgalery.domain.repository.VaultRepository by vault {
            override suspend fun restoredIfTagDeleted(tagId: Long): Int {
                release.await()
                return vault.restoredIfTagDeleted(tagId)
            }
        }
        val viewModel = PrivateTagsViewModel(
            ObservePrivateTagsWithCounts(tags),
            CreateTag(tags, selection),
            RenameTag(tags),
            DeleteTag(tags, selection, coordinator),
            VaultCoordinator(slow, tags),
        )

        viewModel.onIntent(Intent.DeleteClicked(TagWithCount(ana, 1)))
        viewModel.onIntent(Intent.DialogDismissed)
        viewModel.onIntent(Intent.DeleteClicked(TagWithCount(house, 2)))
        release.complete(Unit)

        assertEquals(Dialog.Delete(house, 2, restoredFromVault = 0), viewModel.state.value.dialog)
    }

    @Test
    fun `delete cannot be confirmed before the vault count is known`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        val release = CompletableDeferred<Unit>()
        val slow = object : com.syes.mgalery.domain.repository.VaultRepository by vault {
            override suspend fun restoredIfTagDeleted(tagId: Long): Int {
                release.await()
                return 2
            }
        }
        val viewModel = PrivateTagsViewModel(
            ObservePrivateTagsWithCounts(tags),
            CreateTag(tags, selection),
            RenameTag(tags),
            DeleteTag(tags, selection, coordinator),
            VaultCoordinator(slow, tags),
        )
        viewModel.onIntent(Intent.DeleteClicked(TagWithCount(ana, 1)))
        assertEquals(Dialog.Delete(ana, 1, restoredFromVault = null), viewModel.state.value.dialog)

        viewModel.onIntent(Intent.DeleteConfirmed)

        assertTrue(ana in tags.tagsState.value)
        assertEquals(Dialog.Delete(ana, 1, restoredFromVault = null), viewModel.state.value.dialog)
        release.complete(Unit)
        assertEquals(Dialog.Delete(ana, 1, restoredFromVault = 2), viewModel.state.value.dialog)
        viewModel.onIntent(Intent.DeleteConfirmed)
        assertFalse(ana in tags.tagsState.value)
    }

    @Test
    fun `confirming a delete reconciles the vault`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        val viewModel = viewModel()
        viewModel.onIntent(Intent.DeleteClicked(TagWithCount(ana, 1)))

        viewModel.onIntent(Intent.DeleteConfirmed)

        assertEquals(1, vault.reconcileCalls)
    }

    @Test
    fun `a second confirm while the save is in flight does nothing`() = runTest {
        val release = CompletableDeferred<Unit>()
        var creates = 0
        tags.onCreate = {
            creates++
            release.await()
        }
        val viewModel = viewModel()
        viewModel.onIntent(Intent.CreateClicked)
        viewModel.onIntent(Intent.NameChanged("House"))
        viewModel.onIntent(Intent.NameConfirmed)
        viewModel.onIntent(Intent.NameConfirmed)
        release.complete(Unit)

        assertEquals(1, creates)
        assertNull(viewModel.state.value.dialog)
        assertEquals(1, tags.tagsState.value.count { it.name == "House" })
    }

    @Test
    fun `a late save leaves a dialog opened since untouched`() = runTest {
        val release = CompletableDeferred<Unit>()
        tags.onCreate = { release.await() }
        val viewModel = viewModel()
        viewModel.onIntent(Intent.CreateClicked)
        viewModel.onIntent(Intent.NameChanged("House"))
        viewModel.onIntent(Intent.NameConfirmed)
        viewModel.onIntent(Intent.DialogDismissed)
        viewModel.onIntent(Intent.CreateClicked)
        viewModel.onIntent(Intent.NameChanged("Garden"))
        release.complete(Unit)

        assertEquals(Dialog.Create("Garden"), viewModel.state.value.dialog)
    }
}
