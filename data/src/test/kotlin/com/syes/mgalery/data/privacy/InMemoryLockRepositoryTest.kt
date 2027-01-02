package com.syes.mgalery.data.privacy

import com.syes.mgalery.domain.model.LockState
import org.junit.Assert.assertEquals
import org.junit.Test

class InMemoryLockRepositoryTest {

    @Test
    fun `every process starts locked`() {
        assertEquals(LockState.LOCKED, InMemoryLockRepository().state.value)
    }

    @Test
    fun `set changes the state`() {
        val lock = InMemoryLockRepository()
        lock.set(LockState.UNLOCKED)
        assertEquals(LockState.UNLOCKED, lock.state.value)
    }

    @Test
    fun `every lock counts, even when already locked`() {
        val lock = InMemoryLockRepository()
        lock.set(LockState.LOCKED)
        lock.set(LockState.UNLOCKED)
        lock.set(LockState.LOCKED)
        assertEquals(2L, lock.lockCount.value)
    }
}
