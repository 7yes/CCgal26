package com.syes.mgalery.core.vault

import com.syes.mgalery.data.vault.VaultMoveScheduler
import com.syes.mgalery.data.vault.VaultSweeper
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// Robolectric: the failing-check path logs through android.util.Log.
@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalCoroutinesApi::class)
class VaultMoveRecoveryTest {

    private class CountingScheduler(val failure: RuntimeException? = null) : VaultMoveScheduler {
        var pendingChecks = 0
        var schedules = 0

        override fun schedule() {
            schedules++
        }

        override suspend fun scheduleIfPending() {
            pendingChecks++
            failure?.let { throw it }
        }
    }

    private class CountingSweeper : VaultSweeper {
        var sweeps = 0

        override suspend fun sweepQuietly() {
            sweeps++
        }
    }

    @Test
    fun `sweeps the vault files once per process, before looking for pending moves`() = runTest {
        val sweeper = CountingSweeper()
        val scheduler = CountingScheduler()

        val recovery = VaultMoveRecovery(scheduler, sweeper, backgroundScope)
        recovery.start()
        recovery.start()
        runCurrent()

        assertEquals(1, sweeper.sweeps)
        assertEquals(1, scheduler.pendingChecks)
    }

    @Test
    fun `checks for pending moves once per process`() = runTest {
        val scheduler = CountingScheduler()
        val recovery = VaultMoveRecovery(scheduler, CountingSweeper(), backgroundScope)

        recovery.start()
        recovery.start()
        runCurrent()

        assertEquals(1, scheduler.pendingChecks)
    }

    @Test
    fun `a failing check never crashes the app scope`() = runTest {
        val scheduler = CountingScheduler(IllegalStateException("db"))

        VaultMoveRecovery(scheduler, CountingSweeper(), backgroundScope).start()
        runCurrent()

        assertEquals(1, scheduler.pendingChecks)
    }
}
