package com.syes.mgalery.data.vault

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.syes.mgalery.data.db.VaultJobState
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.vaultJob
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WorkManagerVaultMoveSchedulerTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: VeilDatabase
    private lateinit var scheduler: WorkManagerVaultMoveScheduler

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        db = inMemoryDatabase()
        scheduler = WorkManagerVaultMoveScheduler(context, db.vaultDao())
    }

    @After
    fun tearDown() = db.close()

    private fun infos(): List<WorkInfo> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWork("vault-moves").get()

    @Test
    fun `schedule creates the unique vault-moves work with the storage constraint`() {
        scheduler.schedule()

        val info = infos().single()
        assertEquals(WorkInfo.State.ENQUEUED, info.state)
        assertTrue(info.constraints.requiresStorageNotLow())
        assertTrue(info.tags.contains(VaultMoveWorker::class.java.name))
    }

    @Test
    fun `a second schedule is appended, never dropped or replaced`() {
        scheduler.schedule()
        scheduler.schedule()

        val states = infos().map { it.state }
        assertEquals(2, states.size)
        assertEquals(1, states.count { it == WorkInfo.State.ENQUEUED })
        assertEquals(1, states.count { it == WorkInfo.State.BLOCKED })
    }

    @Test
    fun `scheduleIfPending does nothing for an empty journal`() = runTest {
        scheduler.scheduleIfPending()

        assertTrue(infos().isEmpty())
    }

    @Test
    fun `scheduleIfPending ignores failed jobs`() = runTest {
        db.vaultDao().insertJob(vaultJob(10, -1, VaultJobState.FAILED))

        scheduler.scheduleIfPending()

        assertTrue(infos().isEmpty())
    }

    @Test
    fun `scheduleIfPending schedules for a queued job`() = runTest {
        db.vaultDao().insertJob(vaultJob(10, -1, VaultJobState.QUEUED))

        scheduler.scheduleIfPending()

        assertEquals(1, infos().size)
    }

    @Test
    fun `scheduleIfPending at every start does not pile up requests`() = runTest {
        db.vaultDao().insertJob(vaultJob(10, -1, VaultJobState.QUEUED))

        repeat(3) { scheduler.scheduleIfPending() }

        assertEquals(1, infos().size)
    }

    @Test
    fun `a running job at the attempt limit becomes FAILED and is not scheduled`() = runTest {
        val dao = db.vaultDao()
        dao.insertJob(
            vaultJob(10, -1, VaultJobState.RUNNING).copy(attempts = VaultMoveWorker.MAX_ATTEMPTS),
        )

        scheduler.scheduleIfPending()

        assertTrue(infos().isEmpty())
        assertEquals(VaultJobState.FAILED, dao.job(10)?.state)
    }

    @Test
    fun `scheduleIfPending schedules for a running job left by a crash`() = runTest {
        db.vaultDao().insertJob(vaultJob(10, -1, VaultJobState.RUNNING))

        scheduler.scheduleIfPending()

        assertEquals(1, infos().size)
    }
}
