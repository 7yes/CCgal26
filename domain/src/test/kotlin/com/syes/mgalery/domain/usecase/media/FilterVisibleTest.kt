package com.syes.mgalery.domain.usecase.media

import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.domain.testing.FakeLockRepository
import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.testing.FakeRevealSelectionRepository
import com.syes.mgalery.domain.testing.FakeTagRepository
import com.syes.mgalery.domain.testing.mediaItem
import com.syes.mgalery.domain.testing.revealedTags
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class FilterVisibleTest {

    private val lock = FakeLockRepository()
    private val selection = FakeRevealSelectionRepository()
    private val tags = FakeTagRepository()
    private val ana = tags.add("Ana", isPrivate = true)
    private val media = FakeMediaRepository().apply {
        items.value = listOf(mediaItem(3), mediaItem(2), mediaItem(1))
        mediaTags[2] = setOf(ana.id)
        privateTagIds += ana.id
    }
    private val filterVisible = FilterVisible(media, revealedTags(lock, selection, tags))

    @Test
    fun `keeps the visible pictures in the given order`() = runTest {
        selection.state.value = setOf(ana.id)

        assertEquals(listOf(1L, 3L), filterVisible(listOf(1L, 2L, 3L, 99L)))

        lock.set(LockState.UNLOCKED)
        assertEquals(listOf(1L, 2L, 3L), filterVisible(listOf(1L, 2L, 3L, 99L)))
    }

    @Test
    fun `nothing asked for, nothing kept`() = runTest {
        assertEquals(emptyList<Long>(), filterVisible(emptyList()))
    }
}
