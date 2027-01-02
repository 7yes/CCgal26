package com.syes.mgalery.data.vault

import com.syes.mgalery.data.db.FavoriteEntity
import com.syes.mgalery.data.db.VaultJobState
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.testing.inMemoryDatabase
import java.util.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Model-based failure injection for the vault pipeline (M6 Task 12a).
 *
 * [randomSequencesKeepEveryInvariant] runs [SEEDS] seeded sequences of 10 to 25 random operations
 * (enqueue, run a job or the worker, stop mid-item, consent granted / denied / partial / lost to a
 * crash, un-private, move out, sync with FULL / PARTIAL / NONE access, a failing volume or a
 * partial id list, tag and favorite changes, another app editing or deleting an original, armed
 * failures inside the cipher, the writer and every probe step, hard kills, clock jumps) against the
 * real Room, mover, originals step, worker, syncer and cipher over a fake MediaStore. After EVERY
 * operation and every simulated restart [World.check] proves:
 *
 * - I1 no data is lost: every protected content is still in the MediaStore original, a verifying
 *   vault copy or a published restored copy (by content hash);
 * - I2 no early delete: an original leaves the MediaStore only through a consent whose item is
 *   ENCRYPTED with a verifying copy of the same content, and a SECURED item has no original;
 * - I3 files match rows, and a sweep 48 hours later keeps every known file and removes the rest;
 * - I4 tags and favorites survive a commit, a cancel and a restore, never gaining a private tag;
 * - I5 the grid (`paged` and `visibleIds`, every private tag revealed) never shows one content twice;
 * - I6 job and item states move only along legal transitions (observed at every probe), vault ids
 *   are never reused, SECURED has no original columns, `restoreUri` belongs to RESTORING;
 * - I7 no private tag is carried for a vault or restored fingerprint, and nothing but an explicit
 *   enqueue ever creates a job;
 * - I8 every Failed or Stopped result leaves the original, the encrypted copy and the files as
 *   they were (no new files, nothing partial);
 * - I9 a reconcile never lowers the attempts of a RESTORING item; I10 an original is never deleted
 *   for an item without a private tag;
 * - I11 an item the user deleted for good is gone from every table and never comes back, and no
 *   file of it survives the deletion or (after a crash between rows and files) the next sweep;
 * - I12 an item still being secured or restored is never deleted (the delete is refused, nothing
 *   changes).
 *
 * A failure reports the seed and the full operation log, so it can be replayed by that seed.
 */
@RunWith(RobolectricTestRunner::class)
class VaultInvariantTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val databases = mutableListOf<VeilDatabase>()

    @After
    fun tearDown() {
        databases.forEach { it.close() }
    }

    private fun world(sizes: List<Int>, seed: Long = 1): World {
        val db = inMemoryDatabase()
        databases += db
        return World(tmp.newFolder(), db, seed, sizes).also { w -> runBlocking { w.setup() } }
    }

    // --- The model

    @Test
    fun randomSequencesKeepEveryInvariant() {
        for (seed in 1L..SEEDS) {
            val db = inMemoryDatabase()
            val world = World(tmp.newFolder(), db, seed)
            try {
                runBlocking {
                    world.setup()
                    repeat(10 + Random(seed * 31).nextInt(16)) { world.randomOp() }
                    world.settle()
                }
            } catch (e: Throwable) {
                throw AssertionError(
                    "seed $seed: ${e.javaClass.simpleName}: ${e.message}\n" +
                        "--- operation log ---\n${world.logLines.joinToString("\n")}",
                    e,
                )
            } finally {
                db.close()
            }
        }
    }

    // --- Targeted injection

    @Test
    fun `ENOSPC inside the cipher after k bytes fails cleanly and a retry succeeds`() {
        for (k in listOf(0, 1, 777, 2_499)) {
            val w = world(listOf(2_500))
            runBlocking {
                w.explicit += 1
                w.repo.enqueueMoveIn(listOf(1))
                w.faults.encryptIoAfter = k

                val first = w.runMoveIn(1, null)

                assertEquals("k=$k", MoveInResult.Failed(MoveFailure.IO_ERROR, true), first)
                assertTrue("k=$k: files left ${w.fs().keys}", w.fs().isEmpty())
                assertEquals(VaultJobState.FAILED.name, w.observe().jobs.values.single().state)
                w.check("after the failure")

                w.dao.updateJobState(1, VaultJobState.QUEUED, null, w.clock())
                assertTrue("k=$k", w.runMoveIn(1, null) is MoveInResult.Committed)
                w.check("after the retry")
            }
        }
    }

    @Test
    fun `a crash inside the cipher after k bytes leaves nothing the sweep must keep`() {
        val w = world(listOf(2_500))
        runBlocking {
            w.explicit += 1
            w.repo.enqueueMoveIn(listOf(1))
            w.faults.encryptCrashAfter = 1_000

            assertThrows(ChaosCrash::class.java) { runBlocking { w.runMoveIn(1, null) } }
            w.restart()
            w.check("after the restart")
            assertTrue(w.runMoveIn(1, null) is MoveInResult.Committed)
            w.check("after the retry")
        }
    }

    @Test
    fun `ENOSPC from the writer after k bytes fails the restore cleanly and a retry succeeds`() {
        for (k in listOf(0, 1, 1_234, 2_499)) {
            val w = world(listOf(2_500))
            runBlocking {
                val vaultId = secure(w, 1)
                w.dao.beginRestore(vaultId)
                w.faults.writerIoAfter = k

                val first = w.runMoveOut(vaultId, null)

                assertEquals(
                    "k=$k",
                    MoveOutResult.Failed(RestoreFailure.IO_ERROR, true),
                    first,
                )
                assertTrue("k=$k", w.writerInner.liveRows.isEmpty())
                w.check("after the failure")

                assertTrue("k=$k", w.runMoveOut(vaultId, null) is MoveOutResult.Restored)
                w.check("after the retry")
                assertEquals(1, w.writerInner.liveRows.size)
                assertTrue(w.fs().isEmpty())
            }
        }
    }

    @Test
    fun `stopping a multi-buffer move-in at every poll is resumable and clean`() {
        val w = world(listOf(SIZE_3_5_BUFFERS))
        runBlocking {
            w.explicit += 1
            w.repo.enqueueMoveIn(listOf(1))
            var k = 0
            while (true) {
                val result = w.runMoveIn(1, k)
                w.check("stop after $k polls")
                if (result is MoveInResult.Committed) break
                assertEquals("k=$k", MoveInResult.Stopped, result)
                assertTrue("k=$k: ${w.fs().keys}", w.fs().isEmpty())
                assertTrue(++k < 40)
            }
            // Four buffers plus the end-of-file poll plus the two polls between steps.
            assertTrue("stopped only $k times", k >= 6)
        }
    }

    @Test
    fun `stopping a multi-buffer move-out at every poll is resumable and clean`() {
        val w = world(listOf(SIZE_3_5_BUFFERS))
        runBlocking {
            val vaultId = secure(w, 1)
            w.dao.beginRestore(vaultId)
            var k = 0
            while (true) {
                val result = w.runMoveOut(vaultId, k)
                w.check("stop after $k polls")
                if (result is MoveOutResult.Restored) break
                assertEquals("k=$k", MoveOutResult.Stopped, result)
                assertTrue("k=$k", w.writerInner.liveRows.isEmpty())
                assertTrue(++k < 60)
            }
            assertTrue("stopped only $k times", k >= 10)
            assertEquals(1, w.writerInner.liveRows.size)
        }
    }

    @Test
    fun `a failure inside the move-in commit transaction rolls everything back`() {
        val w = world(listOf(2_500))
        runBlocking {
            val tag = w.regularTags[0]
            w.tagDao.assign(listOf(1), listOf(tag, 1L))
            w.mediaDao.addFavorite(FavoriteEntity(1, 1))
            w.photos[0].tags += listOf(tag, 1L)
            w.photos[0].fav = true
            w.explicit += 1
            w.repo.enqueueMoveIn(listOf(1))
            // The job delete is the transaction's last statement: a throw there is a crash after
            // the vault row, the tags, the favorite and the item were written.
            sql(
                w,
                "CREATE TRIGGER boom BEFORE DELETE ON vault_job BEGIN SELECT RAISE(ABORT, 'boom'); END",
            )

            val result = w.mover.moveIn(1)

            assertEquals(MoveInResult.Failed(MoveFailure.IO_ERROR, true), result)
            assertEquals(0, count(w, "SELECT COUNT(*) FROM media WHERE id < 0"))
            assertEquals(0, count(w, "SELECT COUNT(*) FROM vault_item"))
            assertEquals(0, count(w, "SELECT COUNT(*) FROM media_tags WHERE mediaId < 0"))
            assertEquals(0, count(w, "SELECT COUNT(*) FROM favorites WHERE mediaId < 0"))
            assertEquals(1, count(w, "SELECT COUNT(*) FROM vault_job"))

            sql(w, "DROP TRIGGER boom")
            w.restart()
            w.check("after the restart")
            assertTrue(w.runMoveIn(1, null) is MoveInResult.Committed)
            w.check("after the retry")
        }
    }

    @Test
    fun `a failure inside the finishRestore transaction rolls everything back`() {
        val w = world(listOf(2_500))
        runBlocking {
            val vaultId = secure(w, 1)
            val tag = w.regularTags[0]
            w.tagDao.assign(listOf(vaultId), listOf(tag))
            w.mediaDao.addFavorite(FavoriteEntity(vaultId, 1))
            w.photos[0].tags += tag
            w.photos[0].fav = true
            w.dao.beginRestore(vaultId)
            // The vault row delete is the last statement: tags and favorite were already copied.
            sql(
                w,
                "CREATE TRIGGER boom BEFORE DELETE ON media WHEN old.id < 0 " +
                    "BEGIN SELECT RAISE(ABORT, 'boom'); END",
            )

            val result = w.mover.moveOut(vaultId)

            assertEquals(MoveOutResult.Failed(RestoreFailure.IO_ERROR, true), result)
            assertEquals(1, count(w, "SELECT COUNT(*) FROM vault_item WHERE state = 'RESTORING'"))
            assertEquals(1, count(w, "SELECT COUNT(*) FROM media WHERE id < 0"))
            assertEquals(0, count(w, "SELECT COUNT(*) FROM media_tags WHERE mediaId > 0"))
            assertEquals(0, count(w, "SELECT COUNT(*) FROM favorites WHERE mediaId > 0"))
            assertTrue(w.names("items").isNotEmpty())

            sql(w, "DROP TRIGGER boom")
            w.restart()
            w.check("after the restart")
            assertTrue(w.runMoveOut(vaultId, null) is MoveOutResult.Restored)
            w.check("after the retry")
            assertEquals(1, count(w, "SELECT COUNT(*) FROM media_tags WHERE mediaId > 0"))
            assertEquals(1, count(w, "SELECT COUNT(*) FROM favorites WHERE mediaId > 0"))
        }
    }

    @Test
    fun `two concurrent moveIn calls for one job commit exactly one item`() {
        val w = world(listOf(150_000))
        runBlocking {
            w.explicit += 1
            w.repo.enqueueMoveIn(listOf(1))

            val results = coroutineScope {
                listOf(
                    async(Dispatchers.Default) { w.mover.moveIn(1) },
                    async(Dispatchers.Default) { w.mover.moveIn(1) },
                ).awaitAll()
            }

            assertEquals(1, results.count { it is MoveInResult.Committed })
            assertEquals(1, results.count { it == MoveInResult.Skipped })
            assertEquals(1, count(w, "SELECT COUNT(*) FROM vault_item"))
            assertEquals(1, count(w, "SELECT COUNT(*) FROM media WHERE id < 0"))
            w.check("after the race")
        }
    }

    @Test
    fun `two concurrent moveOut calls restore exactly one copy`() {
        val w = world(listOf(150_000))
        runBlocking {
            val vaultId = secure(w, 1)
            w.dao.beginRestore(vaultId)

            val results = coroutineScope {
                listOf(
                    async(Dispatchers.Default) { w.mover.moveOut(vaultId) },
                    async(Dispatchers.Default) { w.mover.moveOut(vaultId) },
                ).awaitAll()
            }

            assertEquals(1, results.count { it is MoveOutResult.Restored })
            assertEquals(1, results.count { it == MoveOutResult.Skipped })
            assertEquals(1, w.writerInner.liveRows.size)
            w.check("after the race")
        }
    }

    @Test
    fun `a 48 hour clock jump keeps committed and in-flight files and removes orphans`() {
        val w = world(listOf(2_500, 2_600, 2_700))
        runBlocking {
            w.explicit += listOf(1L, 2L, 3L)
            w.repo.enqueueMoveIn(listOf(1, 2, 3))
            assertTrue(w.runMoveIn(1, null) is MoveInResult.Committed)
            // Job 2 dies with its tmp files journaled; job 3 dies after its files got final names.
            w.faults.probe = MoveStep.VERIFIED
            assertThrows(SimulatedCrash::class.java) { runBlocking { w.runMoveIn(2, null) } }
            w.restart()
            w.faults.probe = MoveStep.FILES_COMMITTED
            assertThrows(SimulatedCrash::class.java) { runBlocking { w.runMoveIn(3, null) } }
            w.restart()
            w.storage.itemFile(ORPHAN).writeBytes(byteArrayOf(1, 2, 3))
            w.storage.thumbFile(ORPHAN).writeBytes(byteArrayOf(1, 2, 3))
            w.storage.tmpFile(ORPHAN).apply { parentFile?.mkdirs() }.writeBytes(byteArrayOf(4))
            val committed = w.observe().items.values.single()

            w.sweepAfterJump()

            assertTrue(committed.fileName in w.names("items"))
            assertTrue(ORPHAN !in w.names("items") && ORPHAN !in w.names("thumbs"))
            assertTrue(ORPHAN !in w.names("tmp"))
            w.check("after the sweep")
            // Both interrupted jobs still resume and commit.
            assertTrue(w.runMoveIn(2, null) is MoveInResult.Committed)
            assertTrue(w.runMoveIn(3, null) is MoveInResult.Committed)
            w.check("after the resume")
        }
    }

    @Test
    fun `cancelling a move-in at random moments never loses or duplicates anything`() {
        val rnd = Random(7)
        repeat(20) { round ->
            val w = world(listOf(SIZE_3_5_BUFFERS))
            runBlocking {
                w.explicit += 1
                w.repo.enqueueMoveIn(listOf(1))
                val running = launch(Dispatchers.Default) { w.mover.moveIn(1) }
                delay(rnd.nextInt(30).toLong())
                running.cancelAndJoin()
                w.check("cancelled in round $round")

                val result = w.runMoveIn(1, null)

                assertTrue(
                    "$result",
                    result is MoveInResult.Committed || result == MoveInResult.Skipped,
                )
                w.check("finished in round $round")
                assertEquals(1, count(w, "SELECT COUNT(*) FROM vault_item"))
            }
        }
    }

    @Test
    fun `cancelling a move-out at random moments never loses or duplicates anything`() {
        val rnd = Random(11)
        repeat(20) { round ->
            val w = world(listOf(SIZE_3_5_BUFFERS))
            runBlocking {
                val vaultId = secure(w, 1)
                w.dao.beginRestore(vaultId)
                val running = launch(Dispatchers.Default) { w.mover.moveOut(vaultId) }
                delay(rnd.nextInt(40).toLong())
                running.cancelAndJoin()
                w.check("cancelled in round $round")

                val result = w.runMoveOut(vaultId, null)

                assertTrue(
                    "$result",
                    result is MoveOutResult.Restored || result == MoveOutResult.Skipped,
                )
                w.check("finished in round $round")
                assertEquals(1, w.writerInner.liveRows.size)
            }
        }
    }

    // --- Regression: found by the model (seed 120)

    @Test
    fun `moving out an item whose original vanished behind the index keeps the copy`() {
        val w = world(listOf(2_500))
        runBlocking {
            w.explicit += 1
            w.repo.enqueueMoveIn(listOf(1))
            val vaultId = (w.runMoveIn(1, null) as MoveInResult.Committed).vaultId
            w.check("committed")
            // The system deleted the original (consent) but the process died before the index heard.
            w.store.remove(w.store.keys.single())
            w.source.remove(1)
            w.photos[0].setBytes(null)

            w.repo.enqueueMoveOut(listOf(vaultId))

            w.check("after enqueueMoveOut")
            assertTrue(w.runMoveOut(vaultId, null) is MoveOutResult.Restored)
            w.check("after the restore")
            assertEquals(1, w.writerInner.liveRows.size)
        }
    }

    @Test
    fun `an ENCRYPTED item whose original is hidden is restored, never cancelled`() {
        val w = world(listOf(2_500))
        runBlocking {
            w.explicit += 1
            w.repo.enqueueMoveIn(listOf(1))
            val vaultId = (w.runMoveIn(1, null) as MoveInResult.Committed).vaultId
            w.check("committed")
            // A partial grant that no longer covers the original: its row turns unavailable.
            w.access.current = com.syes.mgalery.domain.model.MediaAccess.PARTIAL
            w.source.selected = emptySet()
            w.syncer.sync()

            w.repo.enqueueMoveOut(listOf(vaultId))

            assertEquals("RESTORING", w.observe().items.getValue(vaultId).state)
            w.check("after enqueueMoveOut")
        }
    }

    // --- Delete from the vault (Task 18)

    @Test
    fun `deleting a secured item keeps every invariant and removes its files`() {
        val w = world(listOf(2_500, 2_600))
        runBlocking {
            val (first, second) = secureTwo(w)

            w.deleteVaultItem(first)
            w.check("after the delete")

            assertEquals(setOf(second), w.observe().items.keys)
            assertEquals(1, w.names("items").size)
            assertEquals(1, w.names("thumbs").size)
        }
    }

    @Test
    fun `a delete that dies after the rows leaves files only the sweep removes`() {
        val w = world(listOf(2_500, 2_600))
        runBlocking {
            val (first, _) = secureTwo(w)

            w.deleteVaultItem(first, dieAfterRows = true)
            w.check("after the crash")
            assertEquals(2, w.names("items").size)

            w.sweepAfterJump()
            w.check("after the sweep")
            assertEquals(1, w.names("items").size)
            assertEquals(1, w.names("thumbs").size)
        }
    }

    @Test
    fun `deleting an item being restored is refused and the restore still finishes`() {
        val w = world(listOf(2_500))
        runBlocking {
            val vaultId = secure(w, 1)
            w.dao.beginRestore(vaultId)

            w.deleteVaultItem(vaultId)
            w.check("after the refused delete")

            assertEquals("RESTORING", w.observe().items.getValue(vaultId).state)
            assertTrue(w.runMoveOut(vaultId, null) is MoveOutResult.Restored)
            w.check("after the restore")
        }
    }

    @Test
    fun `deleting an item still being secured is refused`() {
        val w = world(listOf(2_500))
        runBlocking {
            w.explicit += 1
            w.repo.enqueueMoveIn(listOf(1))
            val vaultId = (w.runMoveIn(1, null) as MoveInResult.Committed).vaultId
            assertEquals("ENCRYPTED", w.observe().items.getValue(vaultId).state)

            w.deleteVaultItem(vaultId)
            w.check("after the refused delete")

            assertEquals("ENCRYPTED", w.observe().items.getValue(vaultId).state)
        }
    }

    // --- Helpers

    /** Moves photo [id] in, deletes its original with consent: a SECURED item. Returns its vault id. */
    private suspend fun secure(w: World, id: Long): Long {
        w.explicit += id
        w.repo.enqueueMoveIn(listOf(id))
        assertTrue(w.runMoveIn(id, null) is MoveInResult.Committed)
        w.grantAll()
        val item = w.observe().items.values.single()
        assertEquals("SECURED", item.state)
        w.check("secured")
        return item.vaultId
    }

    /** Photos 1 and 2 moved in and their originals deleted with consent: two SECURED items. */
    private suspend fun secureTwo(w: World): Pair<Long, Long> {
        w.explicit += listOf(1L, 2L)
        w.repo.enqueueMoveIn(listOf(1, 2))
        assertTrue(w.runMoveIn(1, null) is MoveInResult.Committed)
        assertTrue(w.runMoveIn(2, null) is MoveInResult.Committed)
        w.grantAll()
        val items = w.observe().items.values.sortedByDescending { it.vaultId }
        assertEquals(listOf("SECURED", "SECURED"), items.map { it.state })
        w.check("two secured")
        return items[0].vaultId to items[1].vaultId
    }

    private fun sql(w: World, statement: String) =
        w.db.openHelper.writableDatabase.execSQL(statement)

    private fun count(w: World, query: String): Int =
        w.db.openHelper.readableDatabase.query(query).use {
            it.moveToFirst()
            it.getInt(0)
        }

    private companion object {
        /** About 3.5 cipher buffers of 64 KiB: a multi-buffer item. */
        const val SIZE_3_5_BUFFERS = 229_000
        const val SEEDS = 150L
        const val ORPHAN = "0123456789abcdef0123456789abcdef"
    }
}
