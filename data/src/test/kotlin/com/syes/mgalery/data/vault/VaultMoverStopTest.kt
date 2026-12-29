package com.syes.mgalery.data.vault

import com.syes.mgalery.data.db.VaultJobState
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.testing.inMemoryDatabase
import java.util.concurrent.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A stop request (worker stopped by the system) leaves the job resumable, never FAILED. */
@RunWith(RobolectricTestRunner::class)
class VaultMoverStopTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var db: VeilDatabase
    private lateinit var h: MoverHarness
    private val bytes = randomBytes(300_000, 5)

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        h = MoverHarness(tmp.root, db)
    }

    @After
    fun tearDown() = db.close()

    private suspend fun assertResumable(originalId: Long) {
        val job = h.dao.job(originalId)
        assertNotNull(job)
        assertEquals(VaultJobState.QUEUED, job!!.state)
        assertNull(job.lastError)
        // Being stopped is not an attempt that failed.
        assertEquals(0, job.attempts)
        assertTrue(h.noFiles())
        assertNull(h.dao.item(job.vaultId))
    }

    @Test
    fun `stopped during the copy returns Stopped, QUEUED and no files`() = runTest {
        h.givenOriginal(1, bytes)
        h.enqueue(1)
        var checks = 0

        val result = h.mover.moveIn(1) { ++checks < 3 }

        assertEquals(MoveInResult.Stopped, result)
        assertResumable(1)
    }

    @Test
    fun `stopped right after the copy returns Stopped and leaves nothing`() = runTest {
        h.givenOriginal(1, bytes)
        h.enqueue(1)
        var stop = false
        h.hook = { if (it == MoveStep.COPIED) stop = true }

        val result = h.mover.moveIn(1) { !stop }

        assertEquals(MoveInResult.Stopped, result)
        assertResumable(1)
    }

    @Test
    fun `the next run completes a stopped job`() = runTest {
        h.givenOriginal(1, bytes)
        val job = h.enqueue(1)
        h.mover.moveIn(1) { false }

        val result = h.mover.moveIn(1)

        assertEquals(MoveInResult.Committed(job.vaultId), result)
        assertTrue(h.plain(job.vaultId, job.fileName).contentEquals(bytes))
        assertTrue(h.names("tmp").isEmpty())
    }

    @Test
    fun `coroutine cancellation mid-move requeues the job and rethrows`() = runTest {
        h.givenOriginal(1, bytes)
        h.enqueue(1)
        lateinit var running: Job
        h.thumbnails.onMake = { running.cancel() }

        running = async(Dispatchers.Default) { h.mover.moveIn(1) }

        try {
            running.await()
            fail("the cancellation must propagate")
        } catch (_: CancellationException) {
            // expected
        }
        assertResumable(1)
    }

    @Test
    fun `a retryable failure before the attempt starts still counts an attempt`() = runTest {
        h.givenOriginal(1, bytes)
        h.enqueue(1)
        h.space = 0

        val result = h.mover.moveIn(1)

        assertEquals(MoveInResult.Failed(MoveFailure.NO_SPACE, retryable = true), result)
        assertEquals(1, h.dao.job(1)!!.attempts)
    }

    @Test
    fun `a failure after the attempt started counts it once`() = runTest {
        h.givenOriginal(1, bytes)
        h.enqueue(1)
        h.keys.failStreaming = true

        h.mover.moveIn(1)

        assertEquals(1, h.dao.job(1)!!.attempts)
        assertEquals(VaultJobState.QUEUED, h.dao.job(1)!!.state)
    }
}
