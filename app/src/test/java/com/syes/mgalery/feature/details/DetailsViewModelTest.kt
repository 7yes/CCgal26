package com.syes.mgalery.feature.details

import app.cash.turbine.test
import com.syes.mgalery.core.privacy.PrivacyMode
import com.syes.mgalery.domain.model.GeoPoint
import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.domain.model.MediaType
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.model.TagScope
import com.syes.mgalery.domain.repository.TagRepository
import com.syes.mgalery.domain.testing.FakeLockRepository
import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.testing.FakeRevealSelectionRepository
import com.syes.mgalery.domain.testing.FakeTagRepository
import com.syes.mgalery.domain.testing.mediaDetails
import com.syes.mgalery.domain.testing.revealedTags
import com.syes.mgalery.domain.testing.videoDetails
import com.syes.mgalery.domain.usecase.media.GetMediaDetails
import com.syes.mgalery.domain.usecase.privacy.ObserveMediaHidden
import com.syes.mgalery.domain.usecase.privacy.ObserveVisibleMediaTags
import com.syes.mgalery.domain.usecase.tag.ObserveMediaTags
import com.syes.mgalery.feature.details.DetailsContract.Effect
import com.syes.mgalery.feature.details.DetailsContract.Intent
import com.syes.mgalery.feature.details.DetailsContract.State
import com.syes.mgalery.testing.MainDispatcherRule
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class DetailsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val media = FakeMediaRepository()
    private val tags = FakeTagRepository()

    private val lock = FakeLockRepository()
    private val selection = FakeRevealSelectionRepository()
    private val revealed = revealedTags(lock, selection, tags)

    private fun viewModel(mode: PrivacyMode = PrivacyMode.VEIL, hiddenTags: TagRepository = tags) =
        DetailsViewModel(
            5,
            mode,
            GetMediaDetails(media),
            ObserveMediaTags(tags),
            ObserveVisibleMediaTags(tags, revealed),
            ObserveMediaHidden(hiddenTags, revealed),
        )

    @Test
    fun `loads the details`() = runTest {
        val details = mediaDetails()
        media.detailsById[5] = details
        assertEquals(State(loading = false, details = details), viewModel().state.value)
    }

    @Test
    fun `a video shows its video fields and no camera data`() = runTest {
        val details = videoDetails()
        media.detailsById[5] = details

        val loaded = viewModel().state.value.details!!

        assertEquals(MediaType.Video, loaded.type)
        assertEquals(83_000L, loaded.durationMs)
        assertEquals("video/avc", loaded.videoCodec)
        assertEquals(29.97, loaded.frameRate!!, 0.0)
        assertEquals(12_500_000L, loaded.bitrate)
        assertNull(loaded.make)
        assertNull(loaded.iso)
        assertEquals(details, loaded)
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

    @Test
    fun `a hidden picture shows nothing until Veil reveals it`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        tags.assign(listOf(5), listOf(ana.id))
        media.detailsById[5] = mediaDetails(location = GeoPoint(1.0, 2.0))
        val viewModel = viewModel()

        assertEquals(true, viewModel.state.value.hidden)
        assertNull(viewModel.state.value.details)
        viewModel.effects.test {
            viewModel.onIntent(Intent.OpenInMapsClicked)
            expectNoEvents()
        }

        selection.state.value = setOf(ana.id)
        lock.set(LockState.UNLOCKED)
        assertEquals(false, viewModel.state.value.hidden)
        assertEquals(media.detailsById[5], viewModel.state.value.details)
        assertEquals(listOf(ana), viewModel.state.value.tags)
    }

    @Test
    fun `nothing loads before Veil knows the picture is visible`() = runTest {
        media.detailsById[5] = mediaDetails()
        val known = MutableStateFlow(false)
        val slowTags = object : TagRepository by tags {
            override fun tagsOf(mediaId: Long, scope: TagScope): Flow<List<Tag>> =
                if (scope == TagScope.PRIVATE) {
                    combine(known.filter { it }, tags.tagsOf(mediaId, scope)) { _, list -> list }
                } else {
                    tags.tagsOf(mediaId, scope)
                }
        }
        val viewModel = viewModel(hiddenTags = slowTags)

        assertNull(viewModel.state.value.hidden)
        assertTrue(viewModel.state.value.loading)
        assertNull(viewModel.state.value.details)

        known.value = true
        assertEquals(State(loading = false, details = mediaDetails()), viewModel.state.value)
    }

    @Test
    fun `a lock while open drops the details`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        tags.assign(listOf(5), listOf(ana.id))
        selection.state.value = setOf(ana.id)
        lock.set(LockState.UNLOCKED)
        media.detailsById[5] = mediaDetails()
        val viewModel = viewModel()
        assertEquals(mediaDetails(), viewModel.state.value.details)

        lock.set(LockState.LOCKED)

        assertEquals(true, viewModel.state.value.hidden)
        assertNull(viewModel.state.value.details)
    }

    private fun vaultViewModel(mode: PrivacyMode = PrivacyMode.KEYS) = DetailsViewModel(
        -3,
        mode,
        GetMediaDetails(media),
        ObserveMediaTags(tags),
        ObserveVisibleMediaTags(tags, revealed),
        ObserveMediaHidden(tags, revealed),
    )

    @Test
    fun `a vault item shows its real details and the stored encrypted flag`() = runTest {
        val details = mediaDetails(location = GeoPoint(4.7, -74.0)).copy(name = "Real.jpg")
        media.detailsById[-3] = details

        val state = vaultViewModel().state.value

        assertEquals(State(loading = false, details = details, storedEncrypted = true), state)
    }

    @Test
    fun `a vault video shows its video fields`() = runTest {
        media.detailsById[-3] = videoDetails()

        val state = vaultViewModel().state.value

        assertEquals(MediaType.Video, state.details!!.type)
        assertTrue(state.storedEncrypted)
    }

    @Test
    fun `a normal item is not flagged as stored encrypted`() = runTest {
        media.detailsById[5] = mediaDetails()
        assertEquals(false, viewModel().state.value.storedEncrypted)
    }

    @Test
    fun `a vault item the vault cannot read is not available`() = runTest {
        // Locked, missing and corrupt all reach the sheet as null details (see RoomMediaRepository).
        val state = vaultViewModel().state.value

        assertEquals(State(loading = false, details = null, storedEncrypted = true), state)
    }

    @Test
    fun `open in maps works for a vault item with a location`() = runTest {
        val point = GeoPoint(4.711, -74.0721)
        media.detailsById[-3] = mediaDetails(location = point)
        val viewModel = vaultViewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.OpenInMapsClicked)
            assertEquals(Effect.OpenMap(point), awaitItem())
        }
    }

    @Test
    fun `Veil Keys shows every tag and never hides`() = runTest {
        val beach = tags.add("Beach")
        val ana = tags.add("Ana", isPrivate = true)
        tags.assign(listOf(5), listOf(beach.id, ana.id))

        val state = viewModel(PrivacyMode.KEYS).state.value

        assertEquals(false, state.hidden)
        assertEquals(listOf(ana, beach), state.tags)
    }
}
