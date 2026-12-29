package com.syes.mgalery.feature.tags

import com.syes.mgalery.domain.model.TagNameError
import com.syes.mgalery.domain.model.TagWithCount
import com.syes.mgalery.domain.testing.FakeRevealSelectionRepository
import com.syes.mgalery.domain.testing.FakeTagRepository
import com.syes.mgalery.domain.testing.FakeVaultRepository
import com.syes.mgalery.domain.testing.revealedTags
import com.syes.mgalery.domain.usecase.tag.DeleteTag
import com.syes.mgalery.domain.usecase.tag.ObserveTagsWithCounts
import com.syes.mgalery.domain.usecase.tag.RenameTag
import com.syes.mgalery.domain.usecase.vault.VaultCoordinator
import com.syes.mgalery.feature.tags.TagManagerContract.Dialog
import com.syes.mgalery.feature.tags.TagManagerContract.Intent
import com.syes.mgalery.testing.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class TagManagerViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val tags = FakeTagRepository()

    private fun viewModel() = TagManagerViewModel(
        ObserveTagsWithCounts(tags, revealedTags(tags = tags)),
        RenameTag(tags),
        DeleteTag(
            tags,
            FakeRevealSelectionRepository(),
            VaultCoordinator(FakeVaultRepository(), tags),
        ),
    )

    @Test
    fun `lists regular tags with their photo counts`() = runTest {
        val beach = tags.add("Beach")
        tags.add("Ana", isPrivate = true)
        tags.assign(listOf(1, 2), listOf(beach.id))

        val state = viewModel().state.value

        assertTrue(state.loaded)
        assertEquals(listOf(TagWithCount(beach, 2)), state.tags)
    }

    @Test
    fun `rename saves a valid name and closes the dialog`() = runTest {
        val beach = tags.add("beach")
        val viewModel = viewModel()

        viewModel.onIntent(Intent.RenameClicked(beach))
        assertEquals(Dialog.Rename(beach, "beach"), viewModel.state.value.dialog)
        viewModel.onIntent(Intent.NameChanged("Beach"))
        viewModel.onIntent(Intent.RenameConfirmed)

        assertNull(viewModel.state.value.dialog)
        assertEquals(listOf("Beach"), viewModel.state.value.tags.map { it.tag.name })
    }

    @Test
    fun `another tag's name keeps the dialog open with an inline error`() = runTest {
        val beach = tags.add("Beach")
        tags.add("City")
        val viewModel = viewModel()

        viewModel.onIntent(Intent.RenameClicked(beach))
        viewModel.onIntent(Intent.NameChanged("city"))
        viewModel.onIntent(Intent.RenameConfirmed)
        assertEquals(
            Dialog.Rename(beach, "city", TagNameError.DUPLICATE),
            viewModel.state.value.dialog,
        )

        viewModel.onIntent(Intent.NameChanged("City 2"))
        assertEquals(Dialog.Rename(beach, "City 2"), viewModel.state.value.dialog)
    }

    @Test
    fun `renaming a tag that was deleted meanwhile closes the dialog`() = runTest {
        val beach = tags.add("Beach")
        val viewModel = viewModel()

        viewModel.onIntent(Intent.RenameClicked(beach))
        viewModel.onIntent(Intent.NameChanged("Sea"))
        tags.delete(beach.id)
        viewModel.onIntent(Intent.RenameConfirmed)

        assertNull(viewModel.state.value.dialog)
        assertTrue(viewModel.state.value.tags.isEmpty())
    }

    @Test
    fun `delete asks first, then removes the tag from its photos`() = runTest {
        val beach = tags.add("Beach")
        tags.assign(listOf(1), listOf(beach.id))
        val viewModel = viewModel()

        viewModel.onIntent(Intent.DeleteClicked(TagWithCount(beach, 1)))
        assertEquals(Dialog.Delete(beach, 1), viewModel.state.value.dialog)
        viewModel.onIntent(Intent.DeleteConfirmed)

        assertNull(viewModel.state.value.dialog)
        assertTrue(viewModel.state.value.tags.isEmpty())
        assertEquals(emptySet<Pair<Long, Long>>(), tags.assignments.value)
    }

    @Test
    fun `dismissing keeps the tag`() = runTest {
        val beach = tags.add("Beach")
        val viewModel = viewModel()

        viewModel.onIntent(Intent.DeleteClicked(TagWithCount(beach, 0)))
        viewModel.onIntent(Intent.DialogDismissed)

        assertNull(viewModel.state.value.dialog)
        assertEquals(listOf(beach), viewModel.state.value.tags.map { it.tag })
    }

    @Test
    fun `built-in tags offer no rename or delete`() = runTest {
        val viewModel = viewModel()

        viewModel.onIntent(Intent.RenameClicked(FakeTagRepository.PRIVATE_TAG))
        viewModel.onIntent(Intent.DeleteClicked(TagWithCount(FakeTagRepository.PRIVATE_TAG, 0)))

        assertNull(viewModel.state.value.dialog)
    }

    @Test
    fun `a second Save while the first is in flight renames once`() = runTest {
        val beach = tags.add("Beach")
        val gate = CompletableDeferred<Unit>()
        var renames = 0
        tags.onRename = {
            renames++
            gate.await()
        }
        val viewModel = viewModel()

        viewModel.onIntent(Intent.RenameClicked(beach))
        viewModel.onIntent(Intent.NameChanged("Sea"))
        viewModel.onIntent(Intent.RenameConfirmed)
        viewModel.onIntent(Intent.RenameConfirmed)
        gate.complete(Unit)

        assertEquals(1, renames)
        assertNull(viewModel.state.value.dialog)
        assertEquals(listOf("Sea"), viewModel.state.value.tags.map { it.tag.name })
    }
}
