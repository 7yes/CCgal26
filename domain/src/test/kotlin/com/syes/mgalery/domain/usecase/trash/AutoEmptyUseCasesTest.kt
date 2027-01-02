package com.syes.mgalery.domain.usecase.trash

import com.syes.mgalery.domain.policy.AutoEmptyPolicy
import com.syes.mgalery.domain.testing.FakeAutoEmptyRepository
import com.syes.mgalery.domain.testing.FakeAutoEmptyScheduler
import com.syes.mgalery.domain.testing.TestClock
import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoEmptyUseCasesTest {

    private val store = FakeAutoEmptyRepository()
    private val scheduler = FakeAutoEmptyScheduler()
    private val clock = TestClock(Instant.parse("2026-12-10T10:00:00Z"))
    private val backgrounded = OnAppBackgrounded(store, scheduler, clock)
    private val foregrounded = OnAppForegrounded(store, scheduler, clock)

    @Test
    fun `leaving stores the time and schedules the background empty`() = runTest {
        backgrounded()

        assertEquals(clock.millis(), store.stored)
        assertEquals(AutoEmptyPolicy.GRACE_PERIOD_MILLIS, scheduler.scheduledDelay)
    }

    @Test
    fun `coming back within the grace period cancels everything`() = runTest {
        backgrounded()
        clock.advanceBy(4 * 60 * 1_000)

        assertFalse(foregrounded())
        assertNull(store.stored)
        assertNull(scheduler.scheduledDelay)
        assertEquals(1, scheduler.cancelCount)
    }

    @Test
    fun `coming back after the grace period asks to empty the bin`() = runTest {
        backgrounded()
        clock.advanceBy(6 * 60 * 1_000)

        assertTrue(foregrounded())
        assertNull(store.stored)
    }

    @Test
    fun `a first launch has nothing to empty`() = runTest {
        assertFalse(foregrounded())
        assertEquals(1, scheduler.cancelCount)
    }
}
