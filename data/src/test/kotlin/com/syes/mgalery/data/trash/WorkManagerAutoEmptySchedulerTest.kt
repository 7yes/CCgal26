package com.syes.mgalery.data.trash

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.syes.mgalery.domain.policy.AutoEmptyPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WorkManagerAutoEmptySchedulerTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
    }

    @Test
    fun `keeps one delayed job and cancels it`() {
        val scheduler = WorkManagerAutoEmptyScheduler(context)

        scheduler.schedule(AutoEmptyPolicy.GRACE_PERIOD_MILLIS)
        scheduler.schedule(AutoEmptyPolicy.GRACE_PERIOD_MILLIS)
        val enqueued = infos().filter { it.state == WorkInfo.State.ENQUEUED }
        assertEquals(1, enqueued.size)
        assertEquals(AutoEmptyPolicy.GRACE_PERIOD_MILLIS, enqueued.single().initialDelayMillis)

        scheduler.cancel()
        assertTrue(infos().all { it.state == WorkInfo.State.CANCELLED })
    }

    private fun infos(): List<WorkInfo> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWork(AUTO_EMPTY_WORK).get()
}
