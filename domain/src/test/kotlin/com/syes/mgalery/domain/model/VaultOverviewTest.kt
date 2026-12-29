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

    @Test
    fun `restores that ran out of attempts need attention`() {
        val overview = VaultOverview(
            queued = 0,
            running = 0,
            failed = 1,
            awaitingOriginalDelete = 2,
            restoring = 4,
            secured = 0,
            stalledRestores = 3,
        )
        assertEquals(6, overview.needsAttention)
    }

    // --- The progress state the UI shows

    @Test
    fun `status separates what is running from what waits for the user`() {
        val status = VaultStatus.of(
            VaultOverview(
                queued = 5,
                running = 1,
                failed = 2,
                awaitingOriginalDelete = 3,
                restoring = 6,
                secured = 100,
                needsLocationAccess = 2,
                stalledRestores = 4,
            ),
        )
        // Queued moves waiting for the permission are not "securing"; stalled restores are not
        // "restoring".
        assertEquals(4, status.securing)
        assertEquals(2, status.restoring)
        assertEquals(2, status.needsLocationAccess)
        assertEquals(2, status.failed)
        assertEquals(3, status.awaitingOriginalDelete)
        assertEquals(4, status.stalledRestores)
    }

    @Test
    fun `status of an empty vault is idle`() {
        val status = VaultStatus.of(VaultOverview.EMPTY)
        assertEquals(VaultStatus.IDLE, status)
        assertEquals(false, status.busy)
        assertEquals(false, status.needsAttention)
    }

    @Test
    fun `busy only while the app is moving something`() {
        assertEquals(true, VaultStatus(securing = 1).busy)
        assertEquals(true, VaultStatus(restoring = 1).busy)
        assertEquals(false, VaultStatus(needsLocationAccess = 1, failed = 1).busy)
        assertEquals(true, VaultStatus(needsLocationAccess = 1).needsAttention)
    }
}
