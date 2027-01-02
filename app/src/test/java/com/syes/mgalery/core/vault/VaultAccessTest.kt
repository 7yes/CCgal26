package com.syes.mgalery.core.vault

import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.domain.testing.FakeLockRepository
import kotlin.concurrent.thread
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VaultAccessTest {
    private val lock = FakeLockRepository()
    private val keys = KeysSession()
    private val scope = TestScope(UnconfinedTestDispatcher())
    private val access = VaultAccess(lock, keys, scope)

    @Test
    fun `truth table`() {
        for (veil in listOf(LockState.LOCKED, LockState.UNLOCKED)) {
            for (keysOpen in listOf(false, true)) {
                lock.set(veil)
                if (keysOpen) keys.open() else keys.close()
                val expected = veil == LockState.UNLOCKED || keysOpen
                assertEquals("$veil keys=$keysOpen", expected, access.isOpen())
                assertEquals("$veil keys=$keysOpen", expected, access.isOpenFlow.value)
            }
        }
    }

    @Test
    fun `starts closed`() {
        assertFalse(access.isOpen())
        assertFalse(access.isOpenFlow.value)
    }

    @Test
    fun `the flow follows both sources and only emits changes`() {
        val seen = mutableListOf<Boolean>()
        val job = scope.launch { access.isOpenFlow.collect { seen += it } }
        lock.set(LockState.UNLOCKED)
        keys.open()
        lock.set(LockState.LOCKED)
        keys.close()
        lock.set(LockState.LOCKED)
        assertEquals(listOf(false, true, false), seen)
        job.cancel()
    }

    @Test
    fun `a lock change from a background thread is visible at once`() {
        thread { lock.set(LockState.UNLOCKED) }.join()
        assertTrue(access.isOpen())
        thread { lock.set(LockState.LOCKED) }.join()
        assertFalse(access.isOpen())
        thread { keys.open() }.join()
        assertTrue(access.isOpen())
    }

    @Test
    fun `keys session exposes its flag`() {
        assertFalse(keys.isOpenFlow.value)
        keys.open()
        assertTrue(keys.isOpenFlow.value)
        keys.close()
        assertFalse(keys.isOpenFlow.value)
    }

    @Test
    fun `watcher clears the cache only on open to closed`() {
        val open = MutableStateFlow(false)
        var clears = 0
        VaultAccessWatcher(open, scope) { clears++ }.start()
        assertEquals(0, clears)
        open.value = true
        assertEquals(0, clears)
        open.value = false
        assertEquals(1, clears)
        open.value = false
        assertEquals(1, clears)
        open.value = true
        open.value = false
        assertEquals(2, clears)
    }

    @Test
    fun `watcher started while open clears on the first close`() {
        val open = MutableStateFlow(true)
        var clears = 0
        VaultAccessWatcher(open, scope) { clears++ }.start()
        assertEquals(0, clears)
        open.value = false
        assertEquals(1, clears)
    }
}
