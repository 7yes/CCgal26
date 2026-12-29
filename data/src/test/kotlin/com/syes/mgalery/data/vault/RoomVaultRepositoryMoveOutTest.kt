package com.syes.mgalery.data.vault

import com.syes.mgalery.data.db.FavoriteEntity
import com.syes.mgalery.data.db.TagEntity
import com.syes.mgalery.data.db.VAULT_MAX_ATTEMPTS
import com.syes.mgalery.data.db.VaultItemState
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaRow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** `RoomVaultRepository.enqueueMoveOut` and what the overview, sweep and journal see meanwhile. */
@RunWith(RobolectricTestRunner::class)
class RoomVaultRepositoryMoveOutTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var db: VeilDatabase
    private lateinit var h: MoverHarness
    private val scheduler = FakeVaultMoveScheduler()
    private lateinit var repository: RoomVaultRepository
    private val bytes = randomBytes(20_000, 3)

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        h = MoverHarness(tmp.root, db)
        repository = RoomVaultRepository(h.dao, h.storage, scheduler, h.originals)
    }

    @After
    fun tearDown() = db.close()

    /** ENCRYPTED, original still indexed (the user refused the deletion). */
    private suspend fun givenEncrypted(originalId: Long): Long {
        h.givenOriginal(originalId, bytes)
        // MediaStore still holds it: enqueueMoveOut confirms the original there.
        h.source.add(mediaRow(originalId, size = bytes.size.toLong()))
        val vaultId = h.enqueue(originalId).vaultId
        check(h.mover.moveIn(originalId) is MoveInResult.Committed)
        return vaultId
    }

    @Test
    fun `an ENCRYPTED item whose original is present is cancelled, not restored`() = runTest {
        val vaultId = givenEncrypted(1)
        val beach = db.tagDao().insert(
            TagEntity(name = "Beach", isPrivate = false, isBuiltIn = false),
        )
        db.tagDao().assign(listOf(vaultId), listOf(beach))
        h.mediaDao.addFavorite(FavoriteEntity(vaultId, 3))

        assertEquals(1, repository.enqueueMoveOut(listOf(vaultId)).handled)

        // No file written to MediaStore; the original got the tags and favorite back.
        assertTrue(h.writer.inserted.isEmpty())
        assertEquals(
            listOf(beach),
            db.tagDao().tagsOf(1, includeRegular = true, includePrivate = true).first()
                .map { it.id },
        )
        assertTrue(h.mediaDao.isFavorite(1))
        // Vault row, item and files are gone; nothing to run.
        assertNull(h.mediaDao.get(vaultId))
        assertNull(h.dao.item(vaultId))
        assertTrue(h.noFiles())
        assertEquals(0, scheduler.scheduleCalls)
    }

    @Test
    fun `a SECURED item becomes RESTORING and the worker is scheduled once`() = runTest {
        val vaultId = h.givenSecured(1, bytes)

        assertEquals(1, repository.enqueueMoveOut(listOf(vaultId)).handled)

        assertEquals(VaultItemState.RESTORING, h.dao.item(vaultId)?.state)
        assertEquals(1, scheduler.scheduleCalls)
        assertEquals(1, repository.observeOverview().first().restoring)
    }

    @Test
    fun `an ENCRYPTED item whose original is gone is restored like a secured one`() = runTest {
        val vaultId = givenEncrypted(1)
        db.openHelper.writableDatabase.execSQL("DELETE FROM media WHERE id = 1")
        h.source.remove(1)

        assertEquals(1, repository.enqueueMoveOut(listOf(vaultId)).handled)

        assertEquals(VaultItemState.RESTORING, h.dao.item(vaultId)?.state)
        assertEquals(1, scheduler.scheduleCalls)
    }

    @Test
    fun `an item already RESTORING is idempotent`() = runTest {
        val vaultId = h.givenSecured(1, bytes)

        assertEquals(1, repository.enqueueMoveOut(listOf(vaultId)).handled)
        assertEquals(1, repository.enqueueMoveOut(listOf(vaultId)).handled)

        assertEquals(VaultItemState.RESTORING, h.dao.item(vaultId)?.state)
        assertEquals(1, repository.observeOverview().first().restoring)
    }

    @Test
    fun `unknown and non-vault ids are skipped and nothing is scheduled`() = runTest {
        h.givenOriginal(5, bytes)

        assertEquals(0, repository.enqueueMoveOut(listOf(-999, 5, 0)).handled)

        assertEquals(0, scheduler.scheduleCalls)
        assertNotNull(h.mediaDao.get(5))
    }

    @Test
    fun `a mixed list counts what was handled and schedules once`() = runTest {
        val cancelled = givenEncrypted(1)
        val secured = h.givenSecured(2, bytes)

        val handled = repository.enqueueMoveOut(
            listOf(cancelled, secured, -999, 7, secured),
        ).handled

        assertEquals(2, handled)
        assertNull(h.dao.item(cancelled))
        assertEquals(VaultItemState.RESTORING, h.dao.item(secured)?.state)
        assertEquals(1, scheduler.scheduleCalls)
    }

    @Test
    fun `an empty list does nothing`() = runTest {
        assertEquals(0, repository.enqueueMoveOut(emptyList()).handled)
        assertEquals(0, scheduler.scheduleCalls)
    }

    // --- What the rest of the pipeline sees of a RESTORING item

    @Test
    fun `the files of a RESTORING item stay in the sweep's known names`() = runTest {
        val vaultId = h.givenSecured(1, bytes)
        val item = checkNotNull(h.dao.item(vaultId))
        h.dao.beginRestore(vaultId)

        assertTrue(item.fileName in h.dao.fileNames())
        assertTrue(item.thumbName in h.dao.thumbNames())
        val late = VaultStorage(tmp.root.resolve("vault"), clock = { Long.MAX_VALUE / 2 })
        val sweep = late.sweep(h.dao.fileNames(), h.dao.thumbNames())
        assertEquals(0, sweep.orphanItems + sweep.orphanThumbs)
        assertTrue(h.storage.itemFile(item.fileName).exists())
    }

    @Test
    fun `a RESTORING item counts as vault data and as runnable work until the attempt limit`() =
        runTest {
            val vaultId = h.givenSecured(1, bytes)
            assertFalse(h.dao.hasRunnableJobs())
            assertTrue(h.dao.holdsVaultDataBesides(999))

            h.dao.beginRestore(vaultId)
            assertTrue(h.dao.hasRunnableJobs())

            repeat(VAULT_MAX_ATTEMPTS) { h.dao.recordRestoreFailure(vaultId, "IO_ERROR") }
            assertFalse(h.dao.hasRunnableJobs())
            assertEquals(VAULT_MAX_ATTEMPTS, h.dao.item(vaultId)?.restoreAttempts)
            assertTrue(h.dao.holdsVaultDataBesides(999))
        }

    @Test
    fun `runnable restores are listed oldest first`() = runTest {
        val a = h.givenSecured(1, bytes)
        h.now = 9_000
        val b = h.givenSecured(2, bytes)
        h.dao.beginRestore(b)
        h.dao.beginRestore(a)

        val ids = h.dao.runnableRestores(VAULT_MAX_ATTEMPTS).map { it.mediaId }

        assertEquals(listOf(a, b), ids)
    }
}
