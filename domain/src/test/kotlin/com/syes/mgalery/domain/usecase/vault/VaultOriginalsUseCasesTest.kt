package com.syes.mgalery.domain.usecase.vault

import com.syes.mgalery.domain.model.ConsentKind
import com.syes.mgalery.domain.testing.FakeVaultRepository
import com.syes.mgalery.domain.testing.fakeVaultOriginalsRequest
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VaultOriginalsUseCasesTest {

    private val repository = FakeVaultRepository()
    private val request = RequestVaultOriginalsDelete(repository)
    private val complete = CompleteVaultOriginalsDelete(repository)

    @Test
    fun `request is null when nothing needs deleting`() = runTest {
        assertNull(request())
        assertEquals(1, repository.originalsRequestCalls)
    }

    @Test
    fun `request returns the repository's VAULT_ORIGINALS request`() = runTest {
        val expected = fakeVaultOriginalsRequest(4, 5)
        repository.originalsRequest = expected

        val actual = request()

        assertEquals(expected, actual)
        assertEquals(ConsentKind.VAULT_ORIGINALS, actual?.kind)
    }

    @Test
    fun `complete passes the answer through and returns the secured count`() = runTest {
        val asked = fakeVaultOriginalsRequest(4, 5)

        assertEquals(2, complete(asked, granted = true))
        assertEquals(0, complete(asked, granted = false))

        assertEquals(listOf(asked to true, asked to false), repository.originalsCompleted)
    }
}
