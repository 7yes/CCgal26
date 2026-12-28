package com.syes.mgalery.domain.usecase.vault

import com.syes.mgalery.domain.testing.FakeVaultRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EnqueueVaultMoveInTest {

    private val repository = FakeVaultRepository()
    private val enqueue = EnqueueVaultMoveIn(repository)

    @Test
    fun `drops non-positive ids and duplicates before delegating`() = runTest {
        val queued = enqueue(listOf(5, 0, -3, 5, 7, 7, 2))

        assertEquals(3, queued)
        assertEquals(listOf(listOf(5L, 7L, 2L)), repository.calls)
    }

    @Test
    fun `empty input returns 0 without calling the repository`() = runTest {
        assertEquals(0, enqueue(emptyList()))
        assertTrue(repository.calls.isEmpty())
    }

    @Test
    fun `only invalid ids return 0 without calling the repository`() = runTest {
        assertEquals(0, enqueue(listOf(0, -1, -1)))
        assertTrue(repository.calls.isEmpty())
    }

    @Test
    fun `passes through the repository count`() = runTest {
        assertEquals(2, enqueue(listOf(1, 2)))
        // 2 is already queued, so only 3 is new.
        assertEquals(1, enqueue(listOf(2, 3)))
        assertEquals(0, enqueue(listOf(1, 2, 3)))
    }
}
