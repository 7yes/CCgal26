package com.syes.mgalery.feature.tags

import androidx.lifecycle.viewModelScope
import com.syes.mgalery.domain.model.TagCheck
import com.syes.mgalery.domain.model.TagNameError
import com.syes.mgalery.domain.testing.FakeRevealSelectionRepository
import com.syes.mgalery.domain.testing.FakeTagRepository
import com.syes.mgalery.domain.usecase.tag.AssignTags
import com.syes.mgalery.domain.usecase.tag.CreateTag
import com.syes.mgalery.domain.usecase.tag.ObserveTagCounts
import com.syes.mgalery.domain.usecase.tag.ObserveTags
import com.syes.mgalery.domain.usecase.tag.RemoveTags
import com.syes.mgalery.feature.tags.TagPickerContract.Intent
import com.syes.mgalery.feature.tags.TagPickerContract.Row
import com.syes.mgalery.testing.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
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

    private fun viewModel(vararg mediaIds: Long) = TagPickerViewModel(
        mediaIds.toList(),
        ObserveTags(tags),
        ObserveTagCounts(tags),
        CreateTag(tags, FakeRevealSelectionRepository()),
        AssignTags(tags),
        RemoveTags(tags),
    )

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
}
