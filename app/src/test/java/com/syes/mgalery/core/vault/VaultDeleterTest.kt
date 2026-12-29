package com.syes.mgalery.core.vault

import com.syes.mgalery.core.trash.TrashMessage
import com.syes.mgalery.domain.testing.FakeVaultRepository
import com.syes.mgalery.domain.usecase.vault.DeleteVaultItems
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultDeleterTest {
    private val vault = FakeVaultRepository()
    private val deleter = VaultDeleter(DeleteVaultItems(vault))

    @Test
    fun `nothing to delete says nothing and does not ask the repository`() = runTest {
        val result = deleter.delete(emptyList())

        assertNull(result.message)
        assertTrue(result.proceed)
        assertTrue(vault.deleteCalls.isEmpty())
    }

    @Test
    fun `items already gone say nothing`() = runTest {
        vault.deleted += -1L

        val result = deleter.delete(listOf(-1L))

        assertNull(result.message)
        assertTrue(result.proceed)
    }

    @Test
    fun `a delete reports the count and lets the ordinary part go on`() = runTest {
        val result = deleter.delete(listOf(-1L, -2L))

        assertEquals(TrashMessage.VaultDeleted(2), result.message)
        assertTrue(result.proceed)
    }

    @Test
    fun `kept items are reported and do not stop the ordinary part`() = runTest {
        vault.busyIds = setOf(-2L)

        val result = deleter.delete(listOf(-1L, -2L))

        assertEquals(TrashMessage.VaultDeleted(deleted = 1, kept = 1), result.message)
        assertTrue(result.proceed)
    }

    @Test
    fun `a failed item is reported next to what was deleted and stops the rest`() = runTest {
        vault.failingIds = setOf(-2L)

        val result = deleter.delete(listOf(-1L, -2L))

        assertEquals(TrashMessage.VaultDeleted(deleted = 1, failed = 1), result.message)
        assertEquals(false, result.proceed)
    }

    @Test
    fun `a locked vault stops the rest`() = runTest {
        vault.locked = true

        val result = deleter.delete(listOf(-1L))

        assertEquals(TrashMessage.VaultDeleteFailed, result.message)
        assertEquals(false, result.proceed)
    }

    @Test
    fun `an unexpected exception is a failure that stops the rest`() = runTest {
        vault.onDelete = { error("database closed") }

        val result = deleter.delete(listOf(-1L))

        assertEquals(TrashMessage.VaultDeleteFailed, result.message)
        assertEquals(false, result.proceed)
    }
}
