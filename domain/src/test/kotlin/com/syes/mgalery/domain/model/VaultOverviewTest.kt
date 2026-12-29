package com.syes.mgalery.domain.model

import org.junit.Assert.assertEquals
import org.junit.Test

class VaultOverviewTest {

    @Test
    fun `EMPTY is all zeros`() {
        assertEquals(VaultOverview(0, 0, 0, 0, 0, 0), VaultOverview.EMPTY)
        assertEquals(0, VaultOverview.EMPTY.inProgress)
        assertEquals(0, VaultOverview.EMPTY.needsAttention)
    }

    @Test
    fun `inProgress is queued plus running plus restoring`() {
        val overview = VaultOverview(
            queued = 1,
            running = 2,
            failed = 100,
            awaitingOriginalDelete = 200,
            restoring = 4,
            secured = 300,
        )
        assertEquals(7, overview.inProgress)
    }

    @Test
    fun `needsAttention is failed plus awaitingOriginalDelete`() {
        val overview = VaultOverview(
            queued = 100,
            running = 200,
            failed = 3,
            awaitingOriginalDelete = 5,
            restoring = 300,
            secured = 400,
        )
        assertEquals(8, overview.needsAttention)
    }

    @Test
    fun `moves waiting for the location permission need attention`() {
        val overview = VaultOverview(
            queued = 2,
            running = 0,
            failed = 1,
            awaitingOriginalDelete = 5,
            restoring = 0,
            secured = 0,
            needsLocationAccess = 2,
        )
        assertEquals(8, overview.needsAttention)
    }
}
