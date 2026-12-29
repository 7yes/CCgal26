package com.syes.mgalery.domain.usecase.vault

import com.syes.mgalery.domain.model.VaultDeleteOutcome
import com.syes.mgalery.domain.testing.FakeTrashRepository
import com.syes.mgalery.domain.testing.FakeVaultRepository
import com.syes.mgalery.domain.usecase.trash.RequestDeleteForever
import com.syes.mgalery.domain.usecase.trash.RequestMoveToTrash
import com.syes.mgalery.domain.usecase.trash.RequestRestore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** M6 Task 18: vault items are deleted for good through the vault, never through the bin. */
class DeleteVaultItemsTest {
    private val repository = FakeVaultRepository()
    private val delete = DeleteVaultItems(repository)

    @Test
    fun `drops non-negative ids and duplicates before delegating`() = runTest {
        val outcome = delete(listOf(-5, 0, 3, -5, -7, -7, -2))

        assertEquals(VaultDeleteOutcome(deleted = 3), outcome)
        assertEquals(listOf(listOf(-5L, -7L, -2L)), repository.deleteCalls)
    }

    @Test
    fun `nothing valid deletes nothing without calling the repository`() = runTest {
        assertEquals(VaultDeleteOutcome(0), delete(emptyList()))
        assertEquals(VaultDeleteOutcome(0), delete(listOf(0, 4, 9)))
        assertTrue(repository.deleteCalls.isEmpty())
    }

    @Test
    fun `busy and locked outcomes pass through`() = runTest {
        repository.busyIds = setOf(-2L)

        assertEquals(VaultDeleteOutcome(deleted = 1, busy = 1), delete(listOf(-1, -2)))

        repository.locked = true
        assertEquals(VaultDeleteOutcome.LOCKED, delete(listOf(-3)))
    }

    @Test
    fun `the bin use cases never see a vault id`() = runTest {
        val trash = FakeTrashRepository()

        assertNull(RequestMoveToTrash(trash)(listOf(-1L, -2L)))
        assertNull(RequestDeleteForever(trash)(listOf(-1L)))
        assertNull(RequestRestore(trash)(listOf(-1L)))
        assertEquals(listOf(4L), RequestMoveToTrash(trash)(listOf(-1L, 4L))?.mediaIds)
        assertEquals(listOf(4L), RequestDeleteForever(trash)(listOf(-1L, 4L))?.mediaIds)
        assertEquals(listOf(4L), RequestRestore(trash)(listOf(-1L, 4L))?.mediaIds)
    }

    @Test
    fun `an outcome says whether it changed anything and whether it needs the user`() {
        assertTrue(VaultDeleteOutcome(deleted = 1).changedAnything)
        assertEquals(false, VaultDeleteOutcome(0, busy = 2).changedAnything)
        assertEquals(false, VaultDeleteOutcome.LOCKED.changedAnything)
    }
}
