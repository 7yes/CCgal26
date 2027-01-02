package com.syes.mgalery.data.vault

import com.syes.mgalery.data.db.VaultItemState
import com.syes.mgalery.data.db.VaultJobState
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.testing.inMemoryDatabase
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A crash after every step of the pipeline, then a rerun on the same database and storage. */
@RunWith(RobolectricTestRunner::class)
class VaultMoverResumeTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var db: VeilDatabase
    private lateinit var h: MoverHarness
    private val bytes = randomBytes(12_000, 9)

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        h = MoverHarness(tmp.root, db)
    }

    @After
    fun tearDown() = db.close()

    private suspend fun assertCommittedOnce(vaultId: Long, fileName: String, thumbName: String) {
        val vaultRows = h.mediaDao.countExisting((-1_000L..-1L).toList())
        assertEquals(1, vaultRows)
        assertEquals(VaultItemState.ENCRYPTED, h.dao.item(vaultId)?.state)
        assertTrue(h.dao.jobs().isEmpty())
        // No orphan: exactly the committed files, nothing in tmp.
        assertEquals(setOf(fileName), h.names("items"))
        assertEquals(setOf(thumbName), h.names("thumbs"))
        assertTrue(h.names("tmp").isEmpty())
        assertArrayEquals(bytes, h.plain(vaultId, fileName))
        // The original is untouched.
        assertEquals(1, h.mediaDao.countExisting(listOf(1)))
        // The known names keep every file through a sweep (far in the future: nothing is young).
        val late = VaultStorage(tmp.root.resolve("vault"), clock = { Long.MAX_VALUE / 2 })
        val sweep = late.sweep(h.dao.fileNames(), h.dao.thumbNames(), knownTmpNames = emptySet())
        assertEquals(0, sweep.orphanItems + sweep.orphanThumbs + sweep.staleTmp)
        assertEquals(setOf(fileName), h.names("items"))
    }

    @Test
    fun `a crash after any step before the commit resumes to exactly one committed item`() =
        runTest {
            for (step in listOf(
                MoveStep.COPIED,
                MoveStep.METADATA,
                MoveStep.THUMBNAIL,
                MoveStep.VERIFIED,
                MoveStep.FILES_COMMITTED,
            )) {
                setUpFresh()
                val job = h.enqueue(1)
                h.crashAt(step)

                val crash = assertThrows(SimulatedCrash::class.java) {
                    kotlinx.coroutines.runBlocking { h.mover.moveIn(1) }
                }
                assertEquals(step, crash.step)
                // The journal still holds the job, RUNNING, and nothing is committed.
                val journaled = checkNotNull(h.dao.job(1))
                assertEquals("step $step", VaultJobState.RUNNING, journaled.state)
                assertEquals(1, journaled.attempts)
                assertNull("step $step", h.dao.item(job.vaultId))
                assertNull(h.mediaDao.get(job.vaultId))

                h.hook = null
                assertEquals(
                    "step $step",
                    MoveInResult.Committed(job.vaultId),
                    h.mover.moveIn(1),
                )
                assertCommittedOnce(job.vaultId, job.fileName, job.thumbName)
            }
        }

    @Test
    fun `after a crash following the rename the files sit in items without an item`() = runTest {
        setUpFresh()
        val job = h.enqueue(1)
        h.crashAt(MoveStep.FILES_COMMITTED)
        assertThrows(SimulatedCrash::class.java) {
            kotlinx.coroutines.runBlocking { h.mover.moveIn(1) }
        }

        assertEquals(setOf(job.fileName), h.names("items"))
        assertEquals(setOf(job.thumbName), h.names("thumbs"))
        assertNull(h.dao.item(job.vaultId))

        h.hook = null
        assertEquals(MoveInResult.Committed(job.vaultId), h.mover.moveIn(1))
        assertCommittedOnce(job.vaultId, job.fileName, job.thumbName)
    }

    @Test
    fun `a crash right after the database commit leaves nothing to do`() = runTest {
        setUpFresh()
        val job = h.enqueue(1)
        h.crashAt(MoveStep.DB_COMMITTED)
        assertThrows(SimulatedCrash::class.java) {
            kotlinx.coroutines.runBlocking { h.mover.moveIn(1) }
        }
        // The commit is durable: the job is gone and the item is there.
        assertTrue(h.dao.jobs().isEmpty())
        assertCommittedOnce(job.vaultId, job.fileName, job.thumbName)

        h.hook = null
        assertEquals(MoveInResult.Skipped, h.mover.moveIn(1))
        assertCommittedOnce(job.vaultId, job.fileName, job.thumbName)
    }

    @Test
    fun `several crashes in a row still end with one committed item`() = runTest {
        setUpFresh()
        val job = h.enqueue(1)
        for (step in listOf(MoveStep.COPIED, MoveStep.VERIFIED, MoveStep.FILES_COMMITTED)) {
            h.crashAt(step)
            assertThrows(SimulatedCrash::class.java) {
                kotlinx.coroutines.runBlocking { h.mover.moveIn(1) }
            }
        }
        assertEquals(3, h.dao.job(1)?.attempts)

        h.hook = null
        assertEquals(MoveInResult.Committed(job.vaultId), h.mover.moveIn(1))
        assertCommittedOnce(job.vaultId, job.fileName, job.thumbName)
    }

    @Test
    fun `the journal protects the tmp files of a job in flight`() = runTest {
        setUpFresh()
        h.enqueue(1)
        h.crashAt(MoveStep.THUMBNAIL)
        assertThrows(SimulatedCrash::class.java) {
            kotlinx.coroutines.runBlocking { h.mover.moveIn(1) }
        }

        assertEquals(h.names("tmp"), h.dao.knownTmpNames())
        assertEquals(2, h.names("tmp").size)
    }

    private suspend fun setUpFresh() {
        // Each loop iteration of the step test starts from an empty database and vault.
        db.clearAllTables()
        tmp.root.resolve("vault").deleteRecursively()
        h.hook = null
        h.reader.bytes.clear()
        h.givenOriginal(1, bytes)
    }
}
