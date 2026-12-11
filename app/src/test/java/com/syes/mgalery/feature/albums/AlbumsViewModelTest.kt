package com.syes.mgalery.feature.albums

import app.cash.turbine.test
import com.syes.mgalery.domain.model.Album
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.testing.FakeTrashRepository
import com.syes.mgalery.domain.testing.mediaItem
import com.syes.mgalery.domain.testing.revealedTags
import com.syes.mgalery.domain.usecase.media.ObserveAlbums
import com.syes.mgalery.domain.usecase.trash.ObserveTrashCount
import com.syes.mgalery.feature.albums.AlbumsContract.Effect
import com.syes.mgalery.feature.albums.AlbumsContract.Intent
import com.syes.mgalery.testing.MainDispatcherRule
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class AlbumsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val media = FakeMediaRepository()
    private val trash = FakeTrashRepository()
    private val whatsApp = Album(
        MediaFilter.Folder(7),
        name = "WhatsApp",
        coverUri = "content://media/7",
        count = 3,
    )

    private fun viewModel() = AlbumsViewModel(
        ObserveAlbums(media, revealedTags()),
        ObserveTrashCount(trash, revealedTags()),
    )

    @Test
    fun `state mirrors the albums`() = runTest {
        media.albumsState.update { it.copy(folders = listOf(whatsApp)) }
        assertEquals(listOf(whatsApp), viewModel().state.value.albums?.folders)
    }

    @Test
    fun `clicking an album opens it`() = runTest {
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.AlbumClicked(whatsApp))
            assertEquals(Effect.OpenAlbum(whatsApp), awaitItem())
        }
    }

    @Test
    fun `the bin tile counts what is in the bin`() = runTest {
        trash.trashed.value = listOf(mediaItem(1), mediaItem(2))
        assertEquals(2, viewModel().state.value.binCount)
    }

    @Test
    fun `clicking the bin opens it`() = runTest {
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.BinClicked)
            assertEquals(Effect.OpenBin, awaitItem())
        }
    }
}
