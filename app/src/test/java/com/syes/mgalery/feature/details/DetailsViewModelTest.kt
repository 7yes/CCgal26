package com.syes.mgalery.feature.details

import app.cash.turbine.test
import com.syes.mgalery.domain.model.GeoPoint
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.testing.FakeTagRepository
import com.syes.mgalery.domain.testing.mediaDetails
import com.syes.mgalery.domain.usecase.media.GetMediaDetails
import com.syes.mgalery.domain.usecase.tag.ObserveMediaTags
import com.syes.mgalery.feature.details.DetailsContract.Effect
import com.syes.mgalery.feature.details.DetailsContract.Intent
import com.syes.mgalery.feature.details.DetailsContract.State
import com.syes.mgalery.testing.MainDispatcherRule
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class DetailsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val media = FakeMediaRepository()
    private val tags = FakeTagRepository()

    private fun viewModel() = DetailsViewModel(5, GetMediaDetails(media), ObserveMediaTags(tags))

    @Test
    fun `loads the details`() = runTest {
        val details = mediaDetails()
        media.detailsById[5] = details
        assertEquals(State(loading = false, details = details), viewModel().state.value)
    }

    @Test
    fun `a missing picture stops loading without details`() = runTest {
        assertEquals(State(loading = false, details = null), viewModel().state.value)
    }

    @Test
    fun `open in maps emits the location`() = runTest {
        val point = GeoPoint(4.711, -74.0721)
        media.detailsById[5] = mediaDetails(location = point)
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.OpenInMapsClicked)
            assertEquals(Effect.OpenMap(point), awaitItem())
        }
    }

    @Test
    fun `shows the picture's regular tags and follows changes`() = runTest {
        val beach = tags.add("Beach")
        val ana = tags.add("Ana", isPrivate = true)
        tags.assign(listOf(5), listOf(beach.id, ana.id))
        val viewModel = viewModel()

        assertEquals(listOf(beach), viewModel.state.value.tags)

        tags.remove(listOf(5), listOf(beach.id))
        assertEquals(emptyList<Tag>(), viewModel.state.value.tags)
    }
}
