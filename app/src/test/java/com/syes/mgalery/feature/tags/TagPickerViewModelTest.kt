package com.syes.mgalery.feature.tags

import androidx.lifecycle.viewModelScope
import app.cash.turbine.test
import com.syes.mgalery.core.privacy.PrivacyMode
import com.syes.mgalery.core.ui.AppMessage
import com.syes.mgalery.core.ui.AppMessages
import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.domain.model.TagCheck
import com.syes.mgalery.domain.model.TagNameError
import com.syes.mgalery.domain.repository.TagRepository
import com.syes.mgalery.domain.testing.FakeLockRepository
import com.syes.mgalery.domain.testing.FakeRevealSelectionRepository
import com.syes.mgalery.domain.testing.FakeTagRepository
import com.syes.mgalery.domain.testing.FakeVaultRepository
import com.syes.mgalery.domain.testing.revealedTags
import com.syes.mgalery.domain.usecase.privacy.ObserveAnyMediaHidden
import com.syes.mgalery.domain.usecase.privacy.ObservePickerTags
import com.syes.mgalery.domain.usecase.tag.AssignTags
import com.syes.mgalery.domain.usecase.tag.CreateTag
import com.syes.mgalery.domain.usecase.tag.ObserveTagCounts
import com.syes.mgalery.domain.usecase.tag.ObserveTags
import com.syes.mgalery.domain.usecase.tag.RemoveTags
import com.syes.mgalery.domain.usecase.vault.VaultCoordinator
import com.syes.mgalery.feature.tags.TagPickerContract.Effect
import com.syes.mgalery.feature.tags.TagPickerContract.Intent
import com.syes.mgalery.feature.tags.TagPickerContract.Row
import com.syes.mgalery.testing.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class TagPickerViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val tags = FakeTagRepository()

    private val lock = FakeLockRepository()
    private val selection = FakeRevealSelectionRepository()
    private val appMessages = AppMessages()
    private val vault = FakeVaultRepository()
    private val coordinator = VaultCoordinator(vault, tags)

    private fun viewModel(
        vararg mediaIds: Long,
        mode: PrivacyMode = PrivacyMode.VEIL,
        hiddenTags: TagRepository = tags,
    ) = TagPickerViewModel(
        mediaIds.toList(),
        mode,
        ObserveTags(tags),
        ObservePickerTags(lock, tags),
        ObserveTagCounts(tags),
        CreateTag(tags, selection),
        AssignTags(tags, coordinator),
        RemoveTags(tags, coordinator),
        revealedTags(lock, selection, tags),
        appMessages,
        ObserveAnyMediaHidden(hiddenTags, revealedTags(lock, selection, tags)),
    )

    @Test
    fun `giving a private tag moves the photos into the vault, removing it reconciles`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        selection.state.value = setOf(ana.id)
        lock.set(LockState.UNLOCKED)
        val viewModel = viewModel(1, 2)

        viewModel.onIntent(Intent.TagClicked(Row(ana, TagCheck.NONE)))

        assertEquals(listOf(1L, 2L), vault.enqueued)
        assertEquals(0, vault.reconcileCalls)

        viewModel.onIntent(Intent.TagClicked(Row(ana, TagCheck.ALL)))

        assertEquals(1, vault.reconcileCalls)
    }

    @Test
    fun `a regular tag never touches the vault`() = runTest {
        val beach = tags.add("Beach")
        val viewModel = viewModel(1)

        viewModel.onIntent(Intent.TagClicked(Row(beach, TagCheck.NONE)))

        assertTrue(vault.calls.isEmpty())
    }

    @Test
    fun `lists regular tags with how many of the photos carry each`() = runTest {
        val beach = tags.add("Beach")
        val city = tags.add("City")
        val dogs = tags.add("Dogs")
        tags.add("Ana", isPrivate = true)
        tags.assign(listOf(1, 2), listOf(beach.id))
        tags.assign(listOf(1), listOf(city.id))

        val state = viewModel(1, 2).state.value

        assertEquals(
            listOf(Row(beach, TagCheck.ALL), Row(city, TagCheck.SOME), Row(dogs, TagCheck.NONE)),
            state.rows,
        )
        assertEquals(2, state.mediaCount)
        assertTrue(state.loaded)
    }

    @Test
    fun `a tap gives the tag to every photo unless all of them have it`() = runTest {
        val city = tags.add("City")
        tags.assign(listOf(1), listOf(city.id))
        val viewModel = viewModel(1, 2)

        viewModel.onIntent(Intent.TagClicked(viewModel.state.value.rows.single()))
        assertEquals(TagCheck.ALL, viewModel.state.value.rows.single().check)

        viewModel.onIntent(Intent.TagClicked(viewModel.state.value.rows.single()))
        assertEquals(TagCheck.NONE, viewModel.state.value.rows.single().check)
        assertEquals(emptySet<Pair<Long, Long>>(), tags.assignments.value)
    }

    @Test
    fun `typing filters the tags and offers a new name`() = runTest {
        tags.add("Beach")
        tags.add("Birthday")
        val viewModel = viewModel(1)

        viewModel.onIntent(Intent.QueryChanged("bea"))
        assertEquals(listOf("Beach"), viewModel.state.value.rows.map { it.tag.name })
        assertEquals("bea", viewModel.state.value.newName)

        viewModel.onIntent(Intent.QueryChanged(" beach "))
        assertNull(viewModel.state.value.newName)
    }

    @Test
    fun `create gives the new tag to every photo and clears the field`() = runTest {
        val viewModel = viewModel(1, 2)

        viewModel.onIntent(Intent.QueryChanged("  Trip "))
        viewModel.onIntent(Intent.CreateClicked)

        val trip = viewModel.state.value.rows.single()
        assertEquals("Trip", trip.tag.name)
        assertEquals(TagCheck.ALL, trip.check)
        assertEquals("", viewModel.state.value.query)
        assertEquals(setOf(1L to trip.tag.id, 2L to trip.tag.id), tags.assignments.value)
    }

    @Test
    fun `a name a hidden tag uses shows an inline error until the text changes`() = runTest {
        val viewModel = viewModel(1)

        viewModel.onIntent(Intent.QueryChanged("private"))
        assertEquals("private", viewModel.state.value.newName)
        viewModel.onIntent(Intent.CreateClicked)
        assertEquals(TagNameError.DUPLICATE, viewModel.state.value.error)

        viewModel.onIntent(Intent.QueryChanged("privat"))
        assertNull(viewModel.state.value.error)
    }

    @Test
    fun `a name over the limit shows an inline error`() = runTest {
        val viewModel = viewModel(1)

        viewModel.onIntent(Intent.QueryChanged("a".repeat(41)))
        viewModel.onIntent(Intent.CreateClicked)

        assertEquals(TagNameError.TOO_LONG, viewModel.state.value.error)
        assertTrue(viewModel.state.value.rows.isEmpty())
    }

    @Test
    fun `create does nothing when no name is offered`() = runTest {
        tags.add("Beach")
        val viewModel = viewModel(1)

        viewModel.onIntent(Intent.CreateClicked)
        viewModel.onIntent(Intent.QueryChanged(" beach "))
        viewModel.onIntent(Intent.CreateClicked)

        assertNull(viewModel.state.value.error)
        assertEquals(listOf("Beach"), viewModel.state.value.rows.map { it.tag.name })
        assertEquals(emptySet<Pair<Long, Long>>(), tags.assignments.value)
    }

    @Test
    fun `a decomposed spelling finds the stored composed tag`() = runTest {
        tags.add("Caf\u00E9")
        val viewModel = viewModel(1)

        viewModel.onIntent(Intent.QueryChanged("Cafe\u0301"))

        assertEquals(listOf("Caf\u00E9"), viewModel.state.value.rows.map { it.tag.name })
        assertNull(viewModel.state.value.newName)
    }

    @Test
    fun `a second create while the first is in flight creates one tag`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var creates = 0
        tags.onCreate = {
            creates++
            gate.await()
        }
        val viewModel = viewModel(1)

        viewModel.onIntent(Intent.QueryChanged("Trip"))
        viewModel.onIntent(Intent.CreateClicked)
        viewModel.onIntent(Intent.CreateClicked)
        gate.complete(Unit)

        assertEquals(1, creates)
        assertEquals(listOf("Trip"), viewModel.state.value.rows.map { it.tag.name })
        assertNull(viewModel.state.value.error)
    }

    @Test
    fun `a create that loses the race shows the duplicate error`() = runTest {
        // Another writer takes the name between the check and the insert.
        tags.onCreate = { tags.add("trip", isPrivate = true) }
        val viewModel = viewModel(1)

        viewModel.onIntent(Intent.QueryChanged("Trip"))
        viewModel.onIntent(Intent.CreateClicked)

        assertEquals(TagNameError.DUPLICATE, viewModel.state.value.error)
        assertEquals("Trip", viewModel.state.value.query)
        assertEquals(emptySet<Pair<Long, Long>>(), tags.assignments.value)
    }

    @Test
    fun `a create keeps the text typed while it was in flight`() = runTest {
        val gate = CompletableDeferred<Unit>()
        tags.onCreate = { gate.await() }
        val viewModel = viewModel(1)

        viewModel.onIntent(Intent.QueryChanged("Trip"))
        viewModel.onIntent(Intent.CreateClicked)
        viewModel.onIntent(Intent.QueryChanged("Trip to Rome"))
        gate.complete(Unit)

        assertEquals("Trip to Rome", viewModel.state.value.query)
        assertEquals("Trip to Rome", viewModel.state.value.newName)
        assertTrue(tags.tagsState.value.any { it.name == "Trip" })
    }

    @Test
    fun `a create in flight when the sheet closes still tags the photos`() = runTest {
        val gate = CompletableDeferred<Unit>()
        tags.onCreate = { gate.await() }
        val viewModel = viewModel(1, 2)

        viewModel.onIntent(Intent.QueryChanged("Trip"))
        viewModel.onIntent(Intent.CreateClicked)
        viewModel.viewModelScope.cancel()
        gate.complete(Unit)

        val trip = tags.tagsState.value.single { it.name == "Trip" }
        assertEquals(setOf(1L to trip.id, 2L to trip.id), tags.assignments.value)
    }

    @Test
    fun `private tags are listed while Veil is unlocked`() = runTest {
        val beach = tags.add("Beach")
        val ana = tags.add("Ana", isPrivate = true)
        lock.set(LockState.UNLOCKED)

        assertEquals(
            listOf(ana, beach, FakeTagRepository.PRIVATE_TAG),
            viewModel(1).state.value.rows.map { it.tag },
        )
    }

    @Test
    fun `a private tag outside the selection hides the photos and closes the sheet`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        lock.set(LockState.UNLOCKED)
        val viewModel = viewModel(1, 2)

        viewModel.effects.test {
            viewModel.onIntent(Intent.TagClicked(Row(ana, TagCheck.NONE)))
            assertEquals(Effect.Close, awaitItem())
        }

        assertEquals(setOf(1L to ana.id, 2L to ana.id), tags.assignments.value)
        assertEquals(AppMessage.HiddenByPrivateTag("Ana"), appMessages.messages.first())
    }

    @Test
    fun `a revealed private tag keeps the sheet open`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        selection.state.value = setOf(ana.id)
        lock.set(LockState.UNLOCKED)
        val viewModel = viewModel(1)

        viewModel.effects.test {
            viewModel.onIntent(Intent.TagClicked(Row(ana, TagCheck.NONE)))
            expectNoEvents()
        }
        assertEquals(setOf(1L to ana.id), tags.assignments.value)
    }

    @Test
    fun `a lock that hides one of the photos closes the sheet and stops edits`() = runTest {
        val beach = tags.add("Beach")
        val ana = tags.add("Ana", isPrivate = true)
        tags.assign(listOf(2), listOf(ana.id))
        selection.state.value = setOf(ana.id)
        lock.set(LockState.UNLOCKED)
        val viewModel = viewModel(1, 2)

        viewModel.effects.test {
            expectNoEvents()
            lock.set(LockState.LOCKED)
            assertEquals(Effect.Close, awaitItem())

            viewModel.onIntent(Intent.TagClicked(Row(beach, TagCheck.NONE)))
            viewModel.onIntent(Intent.QueryChanged("Trip"))
            viewModel.onIntent(Intent.CreateClicked)
            expectNoEvents()
        }
        assertEquals(setOf(2L to ana.id), tags.assignments.value)
        assertTrue(tags.tagsState.value.none { it.name == "Trip" })
    }

    @Test
    fun `no edits before Veil knows the photos are visible`() = runTest {
        val beach = tags.add("Beach")
        val known = MutableStateFlow(false)
        val slowTags = object : TagRepository by tags {
            override fun tagCounts(mediaIds: List<Long>): Flow<Map<Long, Int>> =
                combine(known.filter { it }, tags.tagCounts(mediaIds)) { _, counts -> counts }
        }
        val viewModel = viewModel(1, hiddenTags = slowTags)

        viewModel.onIntent(Intent.TagClicked(Row(beach, TagCheck.NONE)))
        assertEquals(emptySet<Pair<Long, Long>>(), tags.assignments.value)

        known.value = true
        viewModel.onIntent(Intent.TagClicked(Row(beach, TagCheck.NONE)))
        assertEquals(setOf(1L to beach.id), tags.assignments.value)
    }

    @Test
    fun `Veil Keys lists every tag and never closes the sheet`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        val viewModel = viewModel(1, mode = PrivacyMode.KEYS)

        assertEquals(
            listOf(ana, FakeTagRepository.PRIVATE_TAG),
            viewModel.state.value.rows.map { it.tag },
        )
        viewModel.effects.test {
            viewModel.onIntent(Intent.TagClicked(viewModel.state.value.rows.first()))
            expectNoEvents()
        }
    }
}
