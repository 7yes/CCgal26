package com.syes.mgalery.data.vault

import com.syes.mgalery.data.db.TagEntity
import com.syes.mgalery.data.db.VAULT_MAX_ATTEMPTS
import com.syes.mgalery.data.db.VaultItemState
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaRow
import com.syes.mgalery.domain.model.VaultMoveOutOutcome
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Task 17: what the private tags say about vault items. A vault item whose row has no private tag
 * must come back out, whatever happened to the request that should have done it; and nothing
 * automatic may reset a restore's attempts.
 */
@RunWith(RobolectricTestRunner::class)
class VaultReconcileTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var db: VeilDatabase
    private lateinit var h: MoverHarness
    private val scheduler = FakeVaultMoveScheduler()
    private lateinit var repository: RoomVaultRepository
    private val bytes = randomBytes(20_000, 5)

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        h = MoverHarness(tmp.root, db)
        repository = RoomVaultRepository(h.dao, h.storage, scheduler, h.originals)
    }

    @After
    fun tearDown() = db.close()

    private suspend fun tag(name: String, isPrivate: Boolean) =
        db.tagDao().insert(TagEntity(name = name, isPrivate = isPrivate, isBuiltIn = false))

    private suspend fun givenEncrypted(originalId: Long): Long {
        h.givenOriginal(originalId, bytes)
        h.source.add(mediaRow(originalId, size = bytes.size.toLong()))
        val vaultId = h.enqueue(originalId).vaultId
        check(h.mover.moveIn(originalId) is MoveInResult.Committed)
        return vaultId
    }

    // --- The queries

    @Test
    fun `items without a private tag are found, the tagged and restoring ones are not`() = runTest {
        val ana = tag("Ana", isPrivate = true)
        val beach = tag("Beach", isPrivate = false)
        val bare = h.givenSecured(1, bytes)
        val onlyRegular = h.givenSecured(2, bytes)
        val tagged = h.givenSecured(3, bytes)
        val restoring = h.givenSecured(4, bytes)
        db.tagDao().assign(listOf(onlyRegular), listOf(beach))
        db.tagDao().assign(listOf(tagged), listOf(ana))
        h.dao.beginRestore(restoring)

        assertEquals(setOf(bare, onlyRegular), h.dao.itemsWithoutPrivateTag().toSet())
    }

    @Test
    fun `ordinary pictures without a private tag exclude private, vault and unknown ids`() =
        runTest {
            val ana = tag("Ana", isPrivate = true)
            val beach = tag("Beach", isPrivate = false)
            h.givenOriginal(1, bytes)
            h.givenOriginal(2, bytes)
            h.givenOriginal(3, bytes)
            db.tagDao().assign(listOf(2), listOf(ana))
            db.tagDao().assign(listOf(3), listOf(beach))
            val vaultId = h.givenSecured(4, bytes)

            val ids = h.dao.ordinaryWithoutPrivateTag(listOf(1, 2, 3, vaultId, 99))

            assertEquals(listOf(1L, 3L), ids)
        }

    @Test
    fun `deleting a tag frees the items that carry no other private tag`() = runTest {
        val ana = tag("Ana", isPrivate = true)
        val house = tag("House", isPrivate = true)
        val beach = tag("Beach", isPrivate = false)
        val onlyAna = h.givenSecured(1, bytes)
        val both = h.givenSecured(2, bytes)
        val anaAndRegular = h.givenSecured(3, bytes)
        val other = h.givenSecured(4, bytes)
        db.tagDao().assign(listOf(onlyAna, both, anaAndRegular), listOf(ana))
        db.tagDao().assign(listOf(both), listOf(house))
        db.tagDao().assign(listOf(anaAndRegular), listOf(beach))
        db.tagDao().assign(listOf(other), listOf(house))

        assertEquals(2, h.dao.countLosingLastPrivateTag(ana))
        assertEquals(1, h.dao.countLosingLastPrivateTag(house))
        assertEquals(0, h.dao.countLosingLastPrivateTag(beach))
        assertEquals(2, repository.restoredIfTagDeleted(ana))
    }

    @Test
    fun `the repository lists only the ordinary pictures a private tag would take`() = runTest {
        val ana = tag("Ana", isPrivate = true)
        h.givenOriginal(1, bytes)
        h.givenOriginal(2, bytes)
        db.tagDao().assign(listOf(2), listOf(ana))

        assertEquals(listOf(1L), repository.withoutPrivateTag(listOf(1, 2, -5, 0, 1)))
        assertEquals(emptyList<Long>(), repository.withoutPrivateTag(listOf(-5, 0)))
    }

    // --- Reconcile

    @Test
    fun `a secured item without a private tag is queued for restoring`() = runTest {
        val ana = tag("Ana", isPrivate = true)
        val bare = h.givenSecured(1, bytes)
        val kept = h.givenSecured(2, bytes)
        db.tagDao().assign(listOf(kept), listOf(ana))

        assertEquals(VaultMoveOutOutcome(1), repository.reconcile())

        assertEquals(VaultItemState.RESTORING, h.dao.item(bare)?.state)
        assertEquals(VaultItemState.SECURED, h.dao.item(kept)?.state)
        assertEquals(1, scheduler.scheduleCalls)
    }

    @Test
    fun `an encrypted item whose original was kept goes back to it, tags included`() = runTest {
        val beach = tag("Beach", isPrivate = false)
        val vaultId = givenEncrypted(1)
        db.tagDao().assign(listOf(vaultId), listOf(beach))

        assertEquals(1, repository.reconcile().handled)

        assertNull(h.dao.item(vaultId))
        assertTrue(h.writer.inserted.isEmpty())
        assertEquals(
            listOf(beach),
            db.tagDao().tagsOf(1, includeRegular = true, includePrivate = true).first().map {
                it.id
            },
        )
    }

    @Test
    fun `nothing to do asks for nothing`() = runTest {
        val ana = tag("Ana", isPrivate = true)
        val vaultId = h.givenSecured(1, bytes)
        db.tagDao().assign(listOf(vaultId), listOf(ana))

        assertEquals(VaultMoveOutOutcome(0), repository.reconcile())

        assertEquals(0, scheduler.scheduleCalls)
        assertEquals(0, scheduler.ifPendingCalls)
    }

    @Test
    fun `reconcile never resets the attempts of a restore`() = runTest {
        val vaultId = h.givenSecured(1, bytes)
        h.dao.beginRestore(vaultId)
        repeat(2) { h.dao.recordRestoreFailure(vaultId, "IO_ERROR") }

        repository.reconcile()
        repository.reconcile()

        val item = checkNotNull(h.dao.item(vaultId))
        assertEquals(2, item.restoreAttempts)
        assertEquals("IO_ERROR", item.lastError)
        // Still runnable: the worker is asked to carry on (without resetting anything).
        assertEquals(2, scheduler.ifPendingCalls)
    }

    @Test
    fun `an exhausted restore stays put and shows up as needing attention`() = runTest {
        val vaultId = h.givenSecured(1, bytes)
        h.dao.beginRestore(vaultId)
        repeat(VAULT_MAX_ATTEMPTS) { h.dao.recordRestoreFailure(vaultId, "IO_ERROR") }

        assertEquals(VaultMoveOutOutcome(0), repository.reconcile())

        assertEquals(VAULT_MAX_ATTEMPTS, h.dao.item(vaultId)?.restoreAttempts)
        assertEquals(0, scheduler.scheduleCalls)
        assertEquals(0, scheduler.ifPendingCalls)
        val overview = repository.observeOverview().first()
        assertEquals(1, overview.restoring)
        assertEquals(1, overview.stalledRestores)
        assertEquals(1, overview.needsAttention)
    }

    @Test
    fun `an explicit request is what gives an exhausted restore new attempts`() = runTest {
        val vaultId = h.givenSecured(1, bytes)
        h.dao.beginRestore(vaultId)
        repeat(VAULT_MAX_ATTEMPTS) { h.dao.recordRestoreFailure(vaultId, "IO_ERROR") }

        repository.reconcile()
        assertEquals(VAULT_MAX_ATTEMPTS, h.dao.item(vaultId)?.restoreAttempts)

        assertEquals(1, repository.enqueueMoveOut(listOf(vaultId)).handled)

        assertEquals(0, h.dao.item(vaultId)?.restoreAttempts)
        assertEquals(0, repository.observeOverview().first().stalledRestores)
    }

    @Test
    fun `an item deferred behind the consent dialog is found again once it is answered`() =
        runTest {
            val ana = tag("Ana", isPrivate = true)
            val vaultId = givenEncrypted(1)
            db.tagDao().assign(listOf(vaultId), listOf(ana))
            val request = checkNotNull(h.originals.request())
            // The tag comes off while the dialog is open.
            db.tagDao().remove(listOf(vaultId), listOf(ana))

            // The dialog is open: nothing is decided, and the reconcile says so.
            assertEquals(VaultMoveOutOutcome(handled = 0, deferred = 1), repository.reconcile())
            assertEquals(VaultItemState.ENCRYPTED, h.dao.item(vaultId)?.state)

            // Refused: the original stays, the next reconcile brings the item back to it.
            h.originals.complete(request, granted = false)
            assertEquals(VaultMoveOutOutcome(1), repository.reconcile())

            assertNull(h.dao.item(vaultId))
            assertNotNull(h.mediaDao.get(1))
        }

    @Test
    fun `the user's retry restarts only the exhausted restores and counts as explicit`() = runTest {
        val stalled = h.givenSecured(1, bytes)
        val running = h.givenSecured(2, bytes)
        h.dao.beginRestore(stalled)
        h.dao.beginRestore(running)
        repeat(VAULT_MAX_ATTEMPTS) { h.dao.recordRestoreFailure(stalled, "IO_ERROR") }
        h.dao.recordRestoreFailure(running, "IO_ERROR")

        assertEquals(listOf(stalled), h.dao.stalledRestoreIds())
        assertEquals(1, repository.retryStalledRestores().handled)

        assertEquals(0, h.dao.item(stalled)?.restoreAttempts)
        assertEquals(1, h.dao.item(running)?.restoreAttempts)
        assertEquals(1, scheduler.scheduleCalls)
        assertEquals(VaultMoveOutOutcome(0), repository.retryStalledRestores())
    }

    @Test
    fun `the consent request never offers the original of an un-privated item`() = runTest {
        val ana = tag("Ana", isPrivate = true)
        val bare = givenEncrypted(1)
        val kept = givenEncrypted(2)
        db.tagDao().assign(listOf(kept), listOf(ana))

        val request = checkNotNull(h.originals.request())

        assertEquals(listOf(2L), request.mediaIds)
        assertEquals(VaultItemState.ENCRYPTED, h.dao.item(bare)?.state)
    }

    @Test
    fun `no request at all when every encrypted item lost its private tag`() = runTest {
        givenEncrypted(1)

        assertNull(h.originals.request())
    }

    @Test
    fun `a stalled restore whose private tag came back is re-secured by the reconcile`() = runTest {
        val ana = tag("Ana", isPrivate = true)
        val vaultId = h.givenSecured(1, bytes)
        h.dao.beginRestore(vaultId)
        repeat(VAULT_MAX_ATTEMPTS) { h.dao.recordRestoreFailure(vaultId, "IO_ERROR") }
        db.tagDao().assign(listOf(vaultId), listOf(ana))

        repository.reconcile()

        val item = checkNotNull(h.dao.item(vaultId))
        assertEquals(VaultItemState.SECURED, item.state)
        assertEquals(0, item.restoreAttempts)
        assertNull(item.lastError)
        assertEquals(0, repository.observeOverview().first().stalledRestores)
    }

    @Test
    fun `a restore still under its attempt limit with its tag back is left to the worker`() =
        runTest {
            val ana = tag("Ana", isPrivate = true)
            val vaultId = h.givenSecured(1, bytes)
            h.dao.beginRestore(vaultId)
            h.dao.recordRestoreFailure(vaultId, "IO_ERROR")
            db.tagDao().assign(listOf(vaultId), listOf(ana))

            repository.reconcile()

            assertEquals(VaultItemState.RESTORING, h.dao.item(vaultId)?.state)
            assertEquals(1, h.dao.item(vaultId)?.restoreAttempts)
        }

    @Test
    fun `an overview without stalled restores reports none`() = runTest {
        val vaultId = h.givenSecured(1, bytes)
        h.dao.beginRestore(vaultId)

        val overview = repository.observeOverview().first()

        assertEquals(1, overview.restoring)
        assertEquals(0, overview.stalledRestores)
    }

    @Test
    fun `granting the location permission only runs what is pending`() = runTest {
        repository.resumePending()

        assertEquals(1, scheduler.ifPendingCalls)
        assertEquals(0, scheduler.scheduleCalls)
    }
}
