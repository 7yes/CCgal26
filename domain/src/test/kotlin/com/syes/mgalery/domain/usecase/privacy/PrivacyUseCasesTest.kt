package com.syes.mgalery.domain.usecase.privacy

import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.domain.testing.FakeLockRepository
import com.syes.mgalery.domain.testing.FakeRevealSelectionRepository
import com.syes.mgalery.domain.testing.FakeTagRepository
import com.syes.mgalery.domain.testing.revealedTags
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyUseCasesTest {

    private val lock = FakeLockRepository()
    private val selection = FakeRevealSelectionRepository()
    private val tags = FakeTagRepository()
    private val revealed = revealedTags(lock, selection, tags)

    @Test
    fun `nothing is revealed while locked`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        selection.state.value = setOf(ana.id)

        assertEquals(emptySet<Long>(), revealed.current())
    }

    @Test
    fun `unlocking reveals the selection and locking hides it again`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        SetTagRevealed(selection)(ana.id, revealed = true)

        UnlockVeil(lock)()
        assertEquals(LockState.UNLOCKED, ObserveLockState(lock)().value)
        assertEquals(setOf(ana.id), revealed.current())

        LockVeil(lock)()
        assertEquals(emptySet<Long>(), revealed.current())
    }

    @Test
    fun `the selection keeps only private tags that exist`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        val beach = tags.add("Beach")
        selection.state.value = setOf(ana.id, beach.id, 99L)

        assertEquals(setOf(ana.id), ObserveRevealSelection(selection, tags)().first())
    }

    @Test
    fun `turning a tag off removes it from the selection`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        SetTagRevealed(selection)(ana.id, revealed = true)
        SetTagRevealed(selection)(ana.id, revealed = false)

        assertEquals(emptySet<Long>(), selection.state.value)
    }

    @Test
    fun `the picker lists private tags only while unlocked`() = runTest {
        val beach = tags.add("Beach")
        val ana = tags.add("Ana", isPrivate = true)
        val picker = ObservePickerTags(lock, tags)

        assertEquals(listOf(beach), picker().first())

        lock.set(LockState.UNLOCKED)
        assertEquals(
            listOf(ana, beach, FakeTagRepository.PRIVATE_TAG),
            picker().first(),
        )
    }

    @Test
    fun `search offers regular tags and revealed private tags`() = runTest {
        val beach = tags.add("Beach")
        val ana = tags.add("Ana", isPrivate = true)
        tags.add("House", isPrivate = true)
        selection.state.value = setOf(ana.id)
        val search = ObserveSearchTags(tags, revealed)

        assertEquals(listOf(beach), search().first())

        lock.set(LockState.UNLOCKED)
        assertEquals(listOf(ana, beach), search().first())
    }

    @Test
    fun `a picture's tags and hidden state follow the strict rule`() = runTest {
        val beach = tags.add("Beach")
        val ana = tags.add("Ana", isPrivate = true)
        val house = tags.add("House", isPrivate = true)
        tags.assign(listOf(1), listOf(beach.id, ana.id))
        tags.assign(listOf(2), listOf(ana.id, house.id))
        selection.state.value = setOf(ana.id)
        val visibleTags = ObserveVisibleMediaTags(tags, revealed)
        val hidden = ObserveMediaHidden(tags, revealed)

        assertEquals(listOf(beach), visibleTags(1).first())
        assertTrue(hidden(1).first())

        lock.set(LockState.UNLOCKED)
        assertEquals(listOf(ana, beach), visibleTags(1).first())
        assertFalse(hidden(1).first())
        // Spec §3.4: selection {ana}, photo {ana, house} stays hidden.
        assertTrue(hidden(2).first())
        assertFalse(hidden(3).first())
    }

    @Test
    fun `a set of pictures is hidden while any one of them is`() = runTest {
        val beach = tags.add("Beach")
        val ana = tags.add("Ana", isPrivate = true)
        val house = tags.add("House", isPrivate = true)
        tags.assign(listOf(1), listOf(beach.id))
        tags.assign(listOf(2), listOf(ana.id))
        tags.assign(listOf(3), listOf(house.id))
        selection.state.value = setOf(ana.id)
        val anyHidden = ObserveAnyMediaHidden(tags, revealed)

        assertFalse(anyHidden(listOf(1L)).first())
        assertTrue(anyHidden(listOf(1L, 2L)).first())
        assertFalse(anyHidden(emptyList()).first())

        lock.set(LockState.UNLOCKED)
        assertFalse(anyHidden(listOf(1L, 2L)).first())
        assertTrue(anyHidden(listOf(1L, 2L, 3L)).first())
    }
}
