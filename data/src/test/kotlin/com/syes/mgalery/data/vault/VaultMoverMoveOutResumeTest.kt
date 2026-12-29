package com.syes.mgalery.data.vault

import com.syes.mgalery.data.db.VaultItemState
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.testing.inMemoryDatabase
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A crash after every step of the move-out, then a rerun on the same database and storage. */
@RunWith(RobolectricTestRunner::class)
class VaultMoverMoveOutResumeTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var db: VeilDatabase
    private lateinit var h: MoverHarness
    private val bytes = randomBytes(12_000, 31)

    @After
    fun tearDown() = db.close()

    private fun fresh() {
        if (::db.isInitialized) db.close()
        db = inMemoryDatabase()
        h = MoverHarness(tmp.newFolder(), db)
    }

    @Test
    fun `a crash after any step resumes to exactly one restored copy`() = runTest {
        for (step in MoveOutStep.entries) {
            fresh()
            val vaultId = h.givenSecured(1, bytes)
            h.dao.beginRestore(vaultId)
            val item = checkNotNull(h.dao.item(vaultId))
            h.crashAtOut(step)

            val crash = assertThrows(SimulatedOutCrash::class.java) {
                runBlocking { h.mover.moveOut(vaultId) }
            }
            assertEquals(step, crash.step)
            val first = h.writer.inserted.single()
            if (step == MoveOutStep.FINISHED) {
                // Everything was applied: the item and its files are gone already.
                assertNull(h.dao.item(vaultId))
            } else {
                // The vault copy is untouched until the DAO finished the restore.
                val left = checkNotNull(h.dao.item(vaultId))
                assertEquals("step $step", VaultItemState.RESTORING, left.state)
                assertTrue("step $step", h.storage.itemFile(item.fileName).exists())
                assertEquals("step $step", first.pending.uri, left.restoreUri)
            }

            h.outHook = null
            val result = h.mover.moveOut(vaultId)

            if (step == MoveOutStep.FINISHED) {
                assertEquals(MoveOutResult.Skipped, result)
            } else {
                assertTrue("step $step: $result", result is MoveOutResult.Restored)
            }
            // Exactly one copy in MediaStore, published, identical; exactly one row in the index.
            val live = h.writer.liveRows
            assertEquals("step $step", 1, live.size)
            assertTrue(live.single().published)
            assertArrayEquals(bytes, live.single().bytes)
            assertEquals(listOf(live.single().pending.id), h.mediaDao.idsIn("external_primary"))
            if (step != MoveOutStep.FINISHED) {
                // The leftover of the first attempt (even a published one) was cleaned.
                assertFalse(first.pending.uri == live.single().pending.uri)
                assertTrue(h.writer.deleted.contains(first.pending.uri))
                assertNull(h.mediaDao.get(first.pending.id))
            }
            assertNull(h.dao.item(vaultId))
            assertNull(h.mediaDao.get(vaultId))
            assertTrue("step $step", h.noFiles())
            assertTrue(h.mediaDao.carriedTags().isEmpty())
        }
    }

    @Test
    fun `a leftover pending row whose uri is already gone is tolerated`() = runTest {
        fresh()
        val vaultId = h.givenSecured(1, bytes)
        h.dao.beginRestore(vaultId)
        h.dao.setRestoreUri(vaultId, "content://media/external_primary/images/media/4242")

        val result = h.mover.moveOut(vaultId)

        assertTrue(result is MoveOutResult.Restored)
        assertEquals(1, h.writer.liveRows.size)
        assertNotNull(h.mediaDao.idsIn("external_primary").singleOrNull())
    }

    @Test
    fun `an interrupted attempt does not count as a failure`() = runTest {
        fresh()
        val vaultId = h.givenSecured(1, bytes)
        h.dao.beginRestore(vaultId)
        h.crashAtOut(MoveOutStep.WRITTEN)
        assertThrows(SimulatedOutCrash::class.java) { runBlocking { h.mover.moveOut(vaultId) } }

        assertEquals(0, h.dao.item(vaultId)?.restoreAttempts)
        assertNull(h.dao.item(vaultId)?.lastError)
    }
}
