package com.syes.mgalery.domain.usecase.media

import app.cash.turbine.test
import com.syes.mgalery.domain.model.Album
import com.syes.mgalery.domain.model.Albums
import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.testing.FakeLockRepository
import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.testing.FakeRevealSelectionRepository
import com.syes.mgalery.domain.testing.FakeTagRepository
import com.syes.mgalery.domain.testing.mediaItem
import com.syes.mgalery.domain.testing.revealedTags
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PrivateMediaUseCasesTest {

    private val lock = FakeLockRepository()
    private val selection = FakeRevealSelectionRepository()
    private val tags = FakeTagRepository()
    private val ana = tags.add("Ana", isPrivate = true)
    private val media = FakeMediaRepository().apply {
        items.value = listOf(mediaItem(3), mediaItem(2), mediaItem(1))
        mediaTags[2] = setOf(ana.id)
        privateTagIds += ana.id
    }
    private val revealed = revealedTags(lock, selection, tags)

    @Test
    fun `positions and share uris skip a private picture until unlocked`() = runTest {
        selection.state.value = setOf(ana.id)
        val position = GetMediaPosition(media, revealed)
        val shareItems = GetShareItems(media, revealed)

        assertNull(position(MediaFilter.All, 2))
        assertEquals(listOf(mediaItem(3).uri), shareItems(listOf(3L, 2L)).map { it.uri })

        lock.set(LockState.UNLOCKED)
        assertEquals(1, position(MediaFilter.All, 2))
        assertEquals(
            listOf(mediaItem(3).uri, mediaItem(2).uri),
            shareItems(listOf(3L, 2L)).map { it.uri },
        )
    }

    @Test
    fun `private browsing ignores the lock`() = runTest {
        assertEquals(0, GetMediaPosition(media, revealed)(MediaFilter.Private(null), 2))
    }

    @Test
    fun `a lock drops the album covers until the albums are queried again`() = runTest {
        val folder = Album(MediaFilter.Folder(7), "Camera", coverUri = "content://2", count = 3)
        val albums = Albums(
            all = Album(MediaFilter.All, name = null, coverUri = "content://2", count = 3),
            favorites = Album(MediaFilter.Favorites, name = null, coverUri = null, count = 0),
            folders = listOf(folder),
        )
        media.albumsState.value = albums
        selection.state.value = setOf(ana.id)
        lock.set(LockState.UNLOCKED)

        ObserveAlbums(media, revealed)().test {
            assertEquals(albums, awaitItem())

            lock.set(LockState.LOCKED)
            val coverless = awaitItem()
            assertEquals(listOf(null), coverless.folders.map { it.coverUri })
            assertNull(coverless.all.coverUri)
            assertEquals(3, coverless.all.count)
            assertEquals("Camera", coverless.folders.single().name)
            // The fake answers the new query at once (it ignores the revealed set).
            assertEquals(albums, awaitItem())
        }
    }
}
