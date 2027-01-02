package com.syes.mgalery.domain.usecase.vault

import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.model.VaultMoveOutOutcome
import com.syes.mgalery.domain.model.VaultOverview
import com.syes.mgalery.domain.model.VaultStatus
import com.syes.mgalery.domain.testing.FakeTagRepository
import com.syes.mgalery.domain.testing.FakeVaultRepository
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class VaultCoordinatorTest {

    private val tags = FakeTagRepository()
    private val vault = FakeVaultRepository()
    private val coordinator = VaultCoordinator(vault, tags)
    private val ana = tags.add("Ana", isPrivate = true)
    private val beach = tags.add("Beach", isPrivate = false)

    // --- Which pictures a tag assignment secures

    @Test
    fun `a private tag makes the pictures without one candidates`() = runTest {
        val candidates = coordinator.candidatesToSecure(listOf(1, 2, 3), listOf(ana.id))

        assertEquals(listOf(1L, 2L, 3L), candidates)
    }

    @Test
    fun `the built-in Private tag counts as a private tag`() = runTest {
        assertEquals(listOf(1L), coordinator.candidatesToSecure(listOf(1), listOf(Tag.PRIVATE_ID)))
    }

    @Test
    fun `a regular tag secures nothing and asks nothing of the vault`() = runTest {
        assertEquals(
            emptyList<Long>(),
            coordinator.candidatesToSecure(listOf(1, 2), listOf(beach.id)),
        )
        assertTrue(vault.withoutPrivateTagCalls.isEmpty())
    }

    @Test
    fun `pictures that were already private before are not candidates`() = runTest {
        // M4 pictures: private tag, never encrypted. Giving them a second private tag must not
        // secure them (Task 21 is the explicit button for those).
        vault.alreadyPrivate += 2

        val candidates = coordinator.candidatesToSecure(listOf(1, 2), listOf(ana.id))

        assertEquals(listOf(1L), candidates)
    }

    @Test
    fun `vault rows are never candidates`() = runTest {
        assertEquals(
            listOf(1L),
            coordinator.candidatesToSecure(listOf(-5, 1, 0), listOf(ana.id)),
        )
    }

    @Test
    fun `a mix of private and regular tags still secures`() = runTest {
        assertEquals(
            listOf(1L),
            coordinator.candidatesToSecure(listOf(1), listOf(beach.id, ana.id)),
        )
    }

    @Test
    fun `secure queues the candidates`() = runTest {
        coordinator.secure(listOf(1, 2))

        assertEquals(listOf(1L, 2L), vault.enqueued)
    }

    @Test
    fun `secure with no candidates asks nothing`() = runTest {
        coordinator.secure(emptyList<Long>())

        assertTrue(vault.calls.isEmpty())
    }

    @Test
    fun `a failing queue never breaks the tag change`() = runTest {
        vault.enqueueFailure = IOException("disk")

        coordinator.secure(listOf(1))

        assertTrue(vault.enqueued.isEmpty())
    }

    @Test
    fun `a cancellation is not swallowed`() = runTest {
        vault.enqueueFailure = CancellationException("stop")
        try {
            coordinator.secure(listOf(1))
            fail("cancellation must propagate")
        } catch (_: CancellationException) {
            // expected
        }
    }

    // --- Reconcile

    @Test
    fun `reconcile answers what the repository did`() = runTest {
        vault.reconcileOutcome = VaultMoveOutOutcome(handled = 2, deferred = 1)

        assertEquals(VaultMoveOutOutcome(2, 1), coordinator.reconcile())
        assertEquals(1, vault.reconcileCalls)
    }

    @Test
    fun `a failing reconcile is quiet and the next one tries again`() = runTest {
        vault.onReconcile = { throw IOException("disk") }

        assertEquals(VaultMoveOutOutcome(0), coordinator.reconcile())

        vault.onReconcile = {}
        vault.reconcileOutcome = VaultMoveOutOutcome(1)
        assertEquals(VaultMoveOutOutcome(1), coordinator.reconcile())
    }

    @Test
    fun `reconciles never overlap`() = runTest {
        var running = 0
        var peak = 0
        vault.onReconcile = {
            running++
            peak = maxOf(peak, running)
            delay(10)
            running--
        }

        List(4) { async { coordinator.reconcile() } }.awaitAll()

        assertEquals(4, vault.reconcileCalls)
        assertEquals(1, peak)
    }

    @Test
    fun `the explicit retry goes to the repository and never from a reconcile`() = runTest {
        vault.retryOutcome = VaultMoveOutOutcome(2)

        coordinator.reconcile()
        assertEquals(0, vault.retryCalls)

        assertEquals(VaultMoveOutOutcome(2), coordinator.retryStalledRestores())
        assertEquals(1, vault.retryCalls)
    }

    // --- Deleting a private tag

    @Test
    fun `the confirmation count is what the repository says`() = runTest {
        vault.restoredByTag[ana.id] = 3

        assertEquals(3, coordinator.restoredByDeleting(ana.id))
        assertEquals(0, coordinator.restoredByDeleting(beach.id))
    }

    // --- Location permission

    @Test
    fun `granting the location permission runs the pending work`() = runTest {
        coordinator.locationAccessGranted()

        assertEquals(1, vault.resumeCalls)
    }

    // --- Status

    @Test
    fun `status follows the overview`() = runTest {
        assertEquals(VaultStatus.IDLE, coordinator.status.first())

        vault.overview.value = VaultOverview(
            queued = 3,
            running = 0,
            failed = 0,
            awaitingOriginalDelete = 0,
            restoring = 0,
            secured = 0,
        )

        assertEquals(VaultStatus(securing = 3), coordinator.status.first())
    }
}
