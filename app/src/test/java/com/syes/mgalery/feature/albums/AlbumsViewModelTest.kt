package com.syes.mgalery.feature.albums

import app.cash.turbine.test
import com.syes.mgalery.domain.model.Album
import com.syes.mgalery.domain.model.Albums
import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.repository.MediaRepository
import com.syes.mgalery.domain.testing.FakeLockRepository
import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.testing.FakeRevealSelectionRepository
import com.syes.mgalery.domain.testing.FakeTagRepository
import com.syes.mgalery.domain.testing.FakeTrashRepository
import com.syes.mgalery.domain.testing.mediaItem
import com.syes.mgalery.domain.testing.revealedTags
import com.syes.mgalery.domain.usecase.media.ObserveAlbums
import com.syes.mgalery.domain.usecase.privacy.ObserveRevealedTags
import com.syes.mgalery.domain.usecase.trash.ObserveTrashCount
import com.syes.mgalery.feature.albums.AlbumsContract.Effect
import com.syes.mgalery.feature.albums.AlbumsContract.Intent
import com.syes.mgalery.testing.MainDispatcherRule
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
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

    private fun viewModel(
        mediaRepository: MediaRepository = media,
        revealed: ObserveRevealedTags = revealedTags(),
    ) = AlbumsViewModel(
        ObserveAlbums(mediaRepository, revealed),
        ObserveTrashCount(trash, revealed),
    )

    @Test
    fun `a lock drops the covers at once, names and counts kept`() = runTest {
        val lock = FakeLockRepository(LockState.UNLOCKED)
        val selection = FakeRevealSelectionRepository()
        val tags = FakeTagRepository()
        selection.state.value = setOf(tags.add("Ana", isPrivate = true).id)
        media.albumsState.update { it.copy(folders = listOf(whatsApp)) }
        val slowWhenLocked = object : MediaRepository by media {
            // The locked query hasn't answered yet.
            override fun albums(revealed: Set<Long>): Flow<Albums> =
                if (revealed.isEmpty()) emptyFlow() else media.albums(revealed)
        }
        val viewModel = viewModel(slowWhenLocked, revealedTags(lock, selection, tags))
        assertEquals(listOf(whatsApp), viewModel.state.value.albums?.folders)

        lock.set(LockState.LOCKED)

        assertEquals(
            listOf(whatsApp.copy(coverUri = null)),
            viewModel.state.value.albums?.folders,
        )
    }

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
