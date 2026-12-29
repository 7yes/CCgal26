package com.syes.mgalery.domain.usecase.vault

import com.syes.mgalery.domain.model.VaultMoveOutOutcome
import com.syes.mgalery.domain.testing.FakeVaultRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EnqueueVaultMoveOutTest {

    private val repository = FakeVaultRepository()
    private val enqueue = EnqueueVaultMoveOut(repository)

    @Test
    fun `drops non-negative ids and duplicates before delegating`() = runTest {
        val outcome = enqueue(listOf(-5, 0, 3, -5, -7, -7, -2))

        assertEquals(VaultMoveOutOutcome(3), outcome)
        assertEquals(listOf(listOf(-5L, -7L, -2L)), repository.moveOutCalls)
    }

    @Test
    fun `empty input handles nothing without calling the repository`() = runTest {
        assertEquals(VaultMoveOutOutcome(0), enqueue(emptyList()))
        assertTrue(repository.moveOutCalls.isEmpty())
    }

    @Test
    fun `only invalid ids handle nothing without calling the repository`() = runTest {
        assertEquals(VaultMoveOutOutcome(0), enqueue(listOf(0, 1, 9)))
        assertTrue(repository.moveOutCalls.isEmpty())
    }

    @Test
    fun `passes through the repository outcome`() = runTest {
        assertEquals(VaultMoveOutOutcome(2), enqueue(listOf(-1, -2)))
        assertEquals(VaultMoveOutOutcome(1), enqueue(listOf(-2, -3)))
        assertEquals(VaultMoveOutOutcome(0), enqueue(listOf(-1, -2, -3)))
    }

    @Test
    fun `items whose original deletion is in flight are deferred, not handled`() = runTest {
        repository.deferredIds = setOf(-2L)

        assertEquals(VaultMoveOutOutcome(handled = 1, deferred = 1), enqueue(listOf(-1, -2)))
    }
}

class SecureVanishedVaultOriginalsTest {
    @Test
    fun `secures what vanished and reports how many`() = runTest {
        val repository = FakeVaultRepository()
        repository.vanishedToSecure = 3

        assertEquals(3, SecureVanishedVaultOriginals(repository)())
        assertEquals(1, repository.secureVanishedCalls)
    }
}
