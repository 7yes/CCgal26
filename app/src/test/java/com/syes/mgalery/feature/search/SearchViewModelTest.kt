package com.syes.mgalery.feature.search

import androidx.paging.PagingData
import androidx.paging.testing.asSnapshot
import app.cash.turbine.test
import com.syes.mgalery.domain.model.AppSettings
import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.domain.testing.FakeLockRepository
import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.testing.FakeRevealSelectionRepository
import com.syes.mgalery.domain.testing.FakeSettingsRepository
import com.syes.mgalery.domain.testing.FakeTagRepository
import com.syes.mgalery.domain.testing.mediaItem
import com.syes.mgalery.domain.testing.revealedTags
import com.syes.mgalery.domain.usecase.privacy.ObserveSearchTags
import com.syes.mgalery.domain.usecase.settings.ObserveAppSettings
import com.syes.mgalery.domain.usecase.settings.SetGridColumns
import com.syes.mgalery.domain.usecase.tag.ObserveTagSearch
import com.syes.mgalery.feature.grid.TimelineItem
import com.syes.mgalery.feature.search.SearchContract.Effect
import com.syes.mgalery.feature.search.SearchContract.Intent
import com.syes.mgalery.testing.MainDispatcherRule
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SearchViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val settings = FakeSettingsRepository(AppSettings(gridColumns = 3))
    private val media = FakeMediaRepository()
    private val tags = FakeTagRepository()

    private val lock = FakeLockRepository()
    private val selection = FakeRevealSelectionRepository()
    private val revealed = revealedTags(lock, selection, tags)

    private fun viewModel() = SearchViewModel(
        ObserveSearchTags(tags, revealed),
        ObserveTagSearch(media, revealed),
        ObserveAppSettings(settings),
        SetGridColumns(settings),
    )

    @Test
    fun `chips list regular tags filtered by the text, selected ones first`() = runTest {
        val beach = tags.add("Beach")
        val birthday = tags.add("Birthday")
        val city = tags.add("City")
        tags.add("Ana", isPrivate = true)
        val viewModel = viewModel()
        assertEquals(listOf(beach, birthday, city), viewModel.state.value.chips)

        viewModel.onIntent(Intent.TagToggled(city.id))
        viewModel.onIntent(Intent.QueryChanged("b"))
        assertEquals(listOf(city, beach, birthday), viewModel.state.value.chips)

        viewModel.onIntent(Intent.QueryChanged("BIRTH "))
        assertEquals(listOf(city, birthday), viewModel.state.value.chips)
    }

    @Test
    fun `selected tags find the photos having all of them, newest first`() = runTest {
        val beach = tags.add("Beach")
        val dogs = tags.add("Dogs")
        media.items.value = listOf(
            mediaItem(3, takenAt = 300),
            mediaItem(2, takenAt = 200),
            mediaItem(1, takenAt = 100),
        )
        media.mediaTags[3] = setOf(beach.id, dogs.id)
        media.mediaTags[2] = setOf(beach.id)
        media.mediaTags[1] = setOf(beach.id, dogs.id)
        val viewModel = viewModel()

        viewModel.onIntent(Intent.TagToggled(beach.id))
        viewModel.onIntent(Intent.TagToggled(dogs.id))

        assertEquals(listOf(3L, 1L), viewModel.results.firstSnapshot().photoIds())
    }

    @Test
    fun `nothing selected finds nothing`() = runTest {
        media.items.value = listOf(mediaItem(1))

        assertTrue(viewModel().results.firstSnapshot().isEmpty())
    }

    @Test
    fun `toggling a selected chip off removes it from the selection`() = runTest {
        val beach = tags.add("Beach")
        val dogs = tags.add("Dogs")
        val viewModel = viewModel()
        viewModel.onIntent(Intent.TagToggled(beach.id))
        viewModel.onIntent(Intent.TagToggled(dogs.id))

        viewModel.onIntent(Intent.TagToggled(beach.id))

        assertEquals(setOf(dogs.id), viewModel.state.value.selected)
    }

    @Test
    fun `a decomposed spelling finds the stored composed chip`() = runTest {
        val cafe = tags.add("Caf\u00E9")
        tags.add("Dogs")
        val viewModel = viewModel()

        viewModel.onIntent(Intent.QueryChanged(" cafe\u0301\n"))

        assertEquals(listOf(cafe), viewModel.state.value.chips)
    }

    @Test
    fun `a deleted tag leaves the selection`() = runTest {
        val beach = tags.add("Beach")
        val viewModel = viewModel()
        viewModel.onIntent(Intent.TagToggled(beach.id))
        assertEquals(setOf(beach.id), viewModel.state.value.selected)

        tags.delete(beach.id)

        assertEquals(emptySet<Long>(), viewModel.state.value.selected)
    }

    @Test
    fun `a result opens the viewer over the search, tags sorted`() = runTest {
        val beach = tags.add("Beach")
        val dogs = tags.add("Dogs")
        val viewModel = viewModel()
        viewModel.onIntent(Intent.TagToggled(dogs.id))
        viewModel.onIntent(Intent.TagToggled(beach.id))

        viewModel.effects.test {
            viewModel.onIntent(Intent.PhotoClicked(7))
            assertEquals(Effect.OpenViewer(listOf(beach.id, dogs.id), 7), awaitItem())
        }
    }

    @Test
    fun `only the built-in tag means no tags to search yet`() = runTest {
        val state = viewModel().state.value

        assertTrue(state.loaded)
        assertFalse(state.hasTags)
        assertTrue(state.chips.isEmpty())
    }

    @Test
    fun `revealed private tags join the chips and leave the search when Veil locks`() = runTest {
        val beach = tags.add("Beach")
        val ana = tags.add("Ana", isPrivate = true)
        selection.state.value = setOf(ana.id)
        lock.set(LockState.UNLOCKED)
        val viewModel = viewModel()
        assertEquals(listOf(ana, beach), viewModel.state.value.chips)
        viewModel.onIntent(Intent.TagToggled(ana.id))

        lock.set(LockState.LOCKED)

        assertEquals(listOf(beach), viewModel.state.value.chips)
        assertEquals(emptySet<Long>(), viewModel.state.value.selected)
    }

    // The fakes serve static pages (no load states), and asSnapshot only returns for those once
    // the flow completes; the ViewModel's cached flow never does, hence take(1).
    private suspend fun Flow<PagingData<TimelineItem>>.firstSnapshot() = take(1).asSnapshot()

    private fun List<TimelineItem>.photoIds() = map { (it as TimelineItem.Photo).media.id }
}
