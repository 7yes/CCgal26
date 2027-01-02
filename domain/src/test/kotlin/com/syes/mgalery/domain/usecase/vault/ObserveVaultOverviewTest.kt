package com.syes.mgalery.domain.usecase.vault

import app.cash.turbine.test
import com.syes.mgalery.domain.model.VaultOverview
import com.syes.mgalery.domain.testing.FakeVaultRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class ObserveVaultOverviewTest {

    @Test
    fun `emits the current overview then every change`() = runTest {
        val repository = FakeVaultRepository()
        val observe = ObserveVaultOverview(repository)

        observe().test {
            assertEquals(VaultOverview.EMPTY, awaitItem())
            val busy = VaultOverview(1, 2, 3, 4, 5, 6)
            repository.overview.value = busy
            assertEquals(busy, awaitItem())
        }
    }
}
