package com.syes.mgalery.data.vault

import com.syes.mgalery.data.db.FavoriteEntity
import com.syes.mgalery.data.db.TagEntity
import com.syes.mgalery.data.db.VaultItemState
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaRow
import com.syes.mgalery.data.testing.vaultMediaEntity
import com.syes.mgalery.domain.model.VaultDeleteOutcome
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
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

/**
 * M6 Task 18: deleting vault items for good. Permanent (no bin, no undo), only for SECURED items
 * (an item still being secured or restored is refused), row first and files second so a crash
 * leaves at worst orphan ciphertext the sweep removes, never a row without files.
 */
@RunWith(RobolectricTestRunner::class)
class VaultDeleteTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var db: VeilDatabase
    private lateinit var h: MoverHarness
    private lateinit var repository: RoomVaultRepository
    private var gateOpen = true
    private val bytes = randomBytes(20_000, 9)

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        h = MoverHarness(tmp.root, db)
        repository = RoomVaultRepository(
            h.dao,
            h.storage,
            FakeVaultMoveScheduler(),
            h.originals,
            VaultGate { gateOpen },
            ShareGrantStore(),
        )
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

    private fun filesOf(vaultId: Long): Pair<String, String?> {
        val item = checkNotNull(runBlockingItem(vaultId))
        return item.fileName to item.thumbName
    }

    private fun runBlockingItem(vaultId: Long) =
        kotlinx.coroutines.runBlocking { h.dao.item(vaultId) }

    private fun rowCount(table: String, where: String) =
        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table WHERE $where").use {
            it.moveToFirst()
            it.getInt(0)
        }

    // --- The happy path

    @Test
    fun `deleting a secured item removes files, rows, tags and favorite`() = runTest {
        val ana = tag("Ana", isPrivate = true)
        val vaultId = h.givenSecured(1, bytes)
        val other = h.givenSecured(2, bytes)
        db.tagDao().assign(listOf(vaultId, other), listOf(ana))
        db.mediaDao().addFavorite(FavoriteEntity(vaultId, 1))
        val (file, thumb) = filesOf(vaultId)
        val (otherFile, otherThumb) = filesOf(other)

        val outcome = repository.deleteItems(listOf(vaultId))

        assertEquals(VaultDeleteOutcome(deleted = 1), outcome)
        assertNull(h.dao.item(vaultId))
        assertNull(h.mediaDao.get(vaultId))
        assertEquals(0, rowCount("media_tags", "mediaId = $vaultId"))
        assertEquals(0, rowCount("favorites", "mediaId = $vaultId"))
        assertFalse(file in h.names("items"))
        assertFalse(checkNotNull(thumb) in h.names("thumbs"))
        // The neighbour is untouched.
        assertNotNull(h.dao.item(other))
        assertTrue(otherFile in h.names("items"))
        assertTrue(checkNotNull(otherThumb) in h.names("thumbs"))
        assertEquals(1, rowCount("media_tags", "mediaId = $other"))
    }

    @Test
    fun `several items go in one call and unknown or repeated ids are ignored`() = runTest {
        val a = h.givenSecured(1, bytes)
        val b = h.givenSecured(2, bytes)

        val outcome = repository.deleteItems(listOf(a, b, a, -999, 5))

        assertEquals(VaultDeleteOutcome(deleted = 2), outcome)
        assertTrue(h.noFiles())
        assertEquals(VaultDeleteOutcome(deleted = 0), repository.deleteItems(listOf(a, b)))
    }

    @Test
    fun `a deleted item never reappears after a sync`() = runTest {
        val vaultId = h.givenSecured(1, bytes)
        repository.deleteItems(listOf(vaultId))

        h.syncer.sync()

        assertNull(h.mediaDao.get(vaultId))
        assertNull(h.dao.item(vaultId))
        assertEquals(0, rowCount("media", "id < 0"))
    }

    @Test
    fun `a deleted vault id is never allocated again`() = runTest {
        val vaultId = h.givenSecured(1, bytes)
        repository.deleteItems(listOf(vaultId))

        h.givenOriginal(2, bytes)
        val next = h.enqueue(2).vaultId

        assertTrue("$next must stay below $vaultId", next < vaultId)
    }

    // --- Refusals

    @Test
    fun `an item still being secured is refused and left untouched`() = runTest {
        val vaultId = givenEncrypted(1)
        val files = filesOf(vaultId)

        val outcome = repository.deleteItems(listOf(vaultId))

        assertEquals(VaultDeleteOutcome(deleted = 0, busy = 1), outcome)
        assertEquals(VaultItemState.ENCRYPTED, h.dao.item(vaultId)?.state)
        assertNotNull(h.mediaDao.get(vaultId))
        assertTrue(files.first in h.names("items"))
        assertTrue(checkNotNull(files.second) in h.names("thumbs"))
    }

    @Test
    fun `an item being restored is never deleted`() = runTest {
        val vaultId = h.givenSecured(1, bytes)
        h.dao.beginRestore(vaultId)
        val files = filesOf(vaultId)

        val outcome = repository.deleteItems(listOf(vaultId))

        assertEquals(VaultDeleteOutcome(deleted = 0, busy = 1), outcome)
        assertEquals(VaultItemState.RESTORING, h.dao.item(vaultId)?.state)
        assertTrue(files.first in h.names("items"))
        // And the restore still runs to the end afterwards.
        h.syncer.sync()
        assertTrue(h.mover.moveOut(vaultId) is MoveOutResult.Restored)
    }

    @Test
    fun `a mixed call deletes the secured ones and reports the busy ones`() = runTest {
        val secured = h.givenSecured(1, bytes)
        val restoring = h.givenSecured(2, bytes)
        h.dao.beginRestore(restoring)
        val encrypted = givenEncrypted(3)

        val outcome = repository.deleteItems(listOf(secured, restoring, encrypted))

        assertEquals(VaultDeleteOutcome(deleted = 1, busy = 2), outcome)
        assertNull(h.dao.item(secured))
        assertNotNull(h.dao.item(restoring))
        assertNotNull(h.dao.item(encrypted))
    }

    @Test
    fun `a closed gate deletes nothing`() = runTest {
        val vaultId = h.givenSecured(1, bytes)
        gateOpen = false

        assertEquals(VaultDeleteOutcome.LOCKED, repository.deleteItems(listOf(vaultId)))

        assertNotNull(h.dao.item(vaultId))
        assertFalse(h.noFiles())
    }

    // --- Concurrency with the lifecycle lock

    @Test
    fun `a delete waits for the lifecycle lock`() = runTest {
        val vaultId = h.givenSecured(1, bytes)
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val holder = launch {
            h.originals.withLifecycleLock {
                held.complete(Unit)
                release.await()
            }
        }
        held.await()

        val deleting = async { repository.deleteItems(listOf(vaultId)) }
        // Real time: the repository works on Dispatchers.IO, the test scheduler's clock is virtual.
        withContext(Dispatchers.IO) { Thread.sleep(150) }

        assertNotNull("deleted while the lock was held", h.dao.item(vaultId))
        assertFalse(deleting.isCompleted)

        release.complete(Unit)
        holder.join()
        assertEquals(VaultDeleteOutcome(deleted = 1), deleting.await())
        assertNull(h.dao.item(vaultId))
    }

    @Test
    fun `one failing item is counted and the others in the batch still go`() = runTest {
        val a = h.givenSecured(1, bytes)
        val bad = h.givenSecured(2, bytes)
        val c = h.givenSecured(3, bytes)
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER boom BEFORE DELETE ON media WHEN old.id = $bad " +
                "BEGIN SELECT RAISE(ABORT, 'boom'); END",
        )
        val badFiles = filesOf(bad)

        val outcome = repository.deleteItems(listOf(a, bad, c))

        assertEquals(VaultDeleteOutcome(deleted = 2, failed = 1), outcome)
        assertNull(h.dao.item(a))
        assertNull(h.dao.item(c))
        // The failed one is untouched: row and files.
        assertNotNull(h.dao.item(bad))
        assertTrue(badFiles.first in h.names("items"))
        assertTrue(checkNotNull(badFiles.second) in h.names("thumbs"))
    }

    @Test
    fun `a cancelled caller is never counted as a failure`() = runTest {
        val vaultId = h.givenSecured(1, bytes)
        val job = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            repository.deleteItems(listOf(vaultId))
        }
        job.cancel()
        job.join()
        // Whatever stage it stopped at, the item is either fully there or fully gone.
        val row = h.dao.item(vaultId)
        assertEquals(row == null, h.mediaDao.get(vaultId) == null)
    }

    // --- Crash points

    @Test
    fun `a crash before the row is deleted changes nothing and a retry deletes`() = runTest {
        val vaultId = h.givenSecured(1, bytes)
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER boom BEFORE DELETE ON media WHEN old.id < 0 " +
                "BEGIN SELECT RAISE(ABORT, 'boom'); END",
        )
        val files = filesOf(vaultId)

        val outcome = repository.deleteItems(listOf(vaultId))

        assertEquals(VaultDeleteOutcome(deleted = 0, failed = 1), outcome)
        assertNotNull(h.dao.item(vaultId))
        assertNotNull(h.mediaDao.get(vaultId))
        assertTrue(files.first in h.names("items"))
        assertTrue(checkNotNull(files.second) in h.names("thumbs"))

        db.openHelper.writableDatabase.execSQL("DROP TRIGGER boom")
        assertEquals(VaultDeleteOutcome(deleted = 1), repository.deleteItems(listOf(vaultId)))
        assertTrue(h.noFiles())
    }

    @Test
    fun `a crash after the row but before the files leaves only orphan files the sweep removes`() =
        runTest {
            val doomed = h.givenSecured(1, bytes)
            val kept = h.givenSecured(2, bytes)
            val (doomedFile, doomedThumb) = filesOf(doomed)
            val (keptFile, keptThumb) = filesOf(kept)

            // The process dies right after the transaction: only the DAO step ran.
            val result = h.dao.deleteSecuredItem(doomed)
            assertEquals(doomedFile, result.fileName)

            // No row points at missing files; the files are orphans.
            assertNull(h.dao.item(doomed))
            assertNull(h.mediaDao.get(doomed))
            assertTrue(doomedFile in h.names("items"))

            // A later process sweeps them once they are past the grace period.
            val later = File(tmp.root, "vault")
            val old = System.currentTimeMillis() - 48L * 60 * 60 * 1000
            later.walkTopDown().filter { it.isFile }.forEach { it.setLastModified(old) }
            RoomVaultSweeper(h.dao, h.storage).sweepQuietly()

            assertFalse(doomedFile in h.names("items"))
            assertFalse(checkNotNull(doomedThumb) in h.names("thumbs"))
            assertTrue(keptFile in h.names("items"))
            assertTrue(checkNotNull(keptThumb) in h.names("thumbs"))
            assertNotNull(h.dao.item(kept))
        }

    @Test
    fun `the DAO step is idempotent and names the files only once`() = runTest {
        val vaultId = h.givenSecured(1, bytes)

        val first = h.dao.deleteSecuredItem(vaultId)
        val second = h.dao.deleteSecuredItem(vaultId)

        assertEquals(com.syes.mgalery.data.db.ItemDeletion.Result.DELETED, first.result)
        assertEquals(com.syes.mgalery.data.db.ItemDeletion.Result.MISSING, second.result)
        assertNull(second.fileName)
    }

    @Test
    fun `a leftover journal job for the id goes with the item`() = runTest {
        val vaultId = h.givenSecured(1, bytes)
        db.openHelper.writableDatabase.execSQL(
            "INSERT INTO vault_job (originalMediaId, vaultId, state, fileName, thumbName, " +
                "attempts, updatedAt) VALUES (77, $vaultId, 'FAILED', '${"a".repeat(32)}', " +
                "'${"b".repeat(32)}', 0, 1)",
        )

        repository.deleteItems(listOf(vaultId))

        assertEquals(0, rowCount("vault_job", "vaultId = $vaultId"))
    }

    // --- The bin never sees a vault row

    @Test
    fun `the bin queries never return a vault row even if one were flagged trashed`() = runTest {
        h.givenOriginal(1, bytes)
        val vaultRow = vaultMediaEntity(-5).copy(isTrashed = true, dateExpires = 5)
        h.mediaDao.upsert(listOf(vaultRow))
        val trash = db.trashDao()

        assertTrue(trash.trashable(listOf(-5)).isEmpty())
        assertTrue(trash.inBin(listOf(-5)).isEmpty())
        assertTrue(trash.allInBin(emptyList()).isEmpty())
        assertTrue(trash.trashedByVeil().isEmpty())
    }
}
