package com.syes.mgalery.domain.usecase.media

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
        val uris = GetMediaUris(media, revealed)

        assertNull(position(MediaFilter.All, 2))
        assertEquals(listOf(mediaItem(3).uri), uris(listOf(3L, 2L)))

        lock.set(LockState.UNLOCKED)
        assertEquals(1, position(MediaFilter.All, 2))
        assertEquals(listOf(mediaItem(3).uri, mediaItem(2).uri), uris(listOf(3L, 2L)))
    }

    @Test
    fun `private browsing ignores the lock`() = runTest {
        assertEquals(0, GetMediaPosition(media, revealed)(MediaFilter.Private(null), 2))
    }
}
