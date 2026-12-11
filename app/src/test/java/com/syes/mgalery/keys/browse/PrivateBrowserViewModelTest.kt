package com.syes.mgalery.keys.browse

import androidx.paging.PagingData
import androidx.paging.testing.asSnapshot
import app.cash.turbine.test
import com.syes.mgalery.domain.model.AppSettings
import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.testing.FakeSettingsRepository
import com.syes.mgalery.domain.testing.FakeTagRepository
import com.syes.mgalery.domain.testing.mediaItem
import com.syes.mgalery.domain.usecase.media.ObservePrivateMedia
import com.syes.mgalery.domain.usecase.settings.ObserveAppSettings
import com.syes.mgalery.domain.usecase.settings.SetGridColumns
import com.syes.mgalery.domain.usecase.tag.ObserveTags
import com.syes.mgalery.feature.grid.TimelineItem
import com.syes.mgalery.keys.browse.PrivateBrowserContract.Effect
import com.syes.mgalery.keys.browse.PrivateBrowserContract.Intent
import com.syes.mgalery.testing.MainDispatcherRule
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    private fun viewModel() = PrivateBrowserViewModel(
        ObserveTags(tags),
        ObservePrivateMedia(media),
        ObserveAppSettings(settings),
        SetGridColumns(settings),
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

    // Static fake pages never complete the cached flow, hence take(1) (as in SearchViewModelTest).
    private suspend fun Flow<PagingData<TimelineItem>>.firstSnapshot() = take(1).asSnapshot()

    private fun List<TimelineItem>.photoIds() = map { (it as TimelineItem.Photo).media.id }
}
