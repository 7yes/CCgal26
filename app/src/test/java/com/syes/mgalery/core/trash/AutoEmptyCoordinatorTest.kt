package com.syes.mgalery.core.trash

import com.syes.mgalery.domain.model.ConsentKind
import com.syes.mgalery.domain.policy.AutoEmptyPolicy
import com.syes.mgalery.domain.testing.FakeAutoEmptyRepository
import com.syes.mgalery.domain.testing.FakeAutoEmptyScheduler
import com.syes.mgalery.domain.testing.FakeConsentRequest
import com.syes.mgalery.domain.testing.FakeTrashRepository
import com.syes.mgalery.domain.testing.TestClock
import com.syes.mgalery.domain.testing.mediaItem
import com.syes.mgalery.domain.usecase.trash.CompleteConsent
import com.syes.mgalery.domain.usecase.trash.OnAppBackgrounded
import com.syes.mgalery.domain.usecase.trash.OnAppForegrounded
import com.syes.mgalery.domain.usecase.trash.RequestAutoEmpty
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AutoEmptyCoordinatorTest {

    private val store = FakeAutoEmptyRepository()
    private val scheduler = FakeAutoEmptyScheduler()
    private val clock = TestClock(Instant.parse("2026-12-10T10:00:00Z"))
    private val trash = FakeTrashRepository().apply {
        trashed.value = listOf(mediaItem(1), mediaItem(2))
        trashedByVeil += 1L
    }
    private val veilTrashed = FakeConsentRequest(ConsentKind.DELETE, listOf(1L))

    private fun TestScope.coordinator() = AutoEmptyCoordinator(
        OnAppBackgrounded(store, scheduler, clock),
        OnAppForegrounded(store, scheduler, clock),
        RequestAutoEmpty(trash),
        CompleteConsent(trash),
        backgroundScope,
    )

    /** Opens the app, leaves it for [awayMillis], comes back. */
    private fun TestScope.leaveAndReturn(coordinator: AutoEmptyCoordinator, awayMillis: Long) {
        coordinator.onForeground()
        runCurrent()
        coordinator.onBackground()
        runCurrent()
        clock.advanceBy(awayMillis)
        coordinator.onForeground()
        runCurrent()
    }

    @Test
    fun `a quick return keeps the bin`() = runTest {
        val coordinator = coordinator()

        leaveAndReturn(coordinator, awayMillis = 60_000)

        assertNull(coordinator.pending.value)
        assertNull(store.stored)
        // One cancel per return to the foreground, and nothing left scheduled.
        assertEquals(2, scheduler.cancelCount)
        assertNull(scheduler.scheduledDelay)
    }

    @Test
    fun `after the grace period the request is handed out once`() = runTest {
        val coordinator = coordinator()

        leaveAndReturn(coordinator, AutoEmptyPolicy.GRACE_PERIOD_MILLIS)

        assertEquals(veilTrashed, coordinator.take())
        assertNull(coordinator.take())
    }

    @Test
    fun `the launch result completes the request`() = runTest {
        val coordinator = coordinator()
        leaveAndReturn(coordinator, AutoEmptyPolicy.GRACE_PERIOD_MILLIS)
        coordinator.take()

        coordinator.onResult(granted = true)
        runCurrent()

        assertEquals(listOf(veilTrashed to true), trash.completed)
    }

    @Test
    fun `a declined launch completes the request as declined`() = runTest {
        val coordinator = coordinator()
        leaveAndReturn(coordinator, AutoEmptyPolicy.GRACE_PERIOD_MILLIS)
        coordinator.take()

        coordinator.onResult(granted = false)
        runCurrent()

        assertEquals(listOf(veilTrashed to false), trash.completed)
    }

    @Test
    fun `a result for a request nobody took is ignored`() = runTest {
        val coordinator = coordinator()
        leaveAndReturn(coordinator, AutoEmptyPolicy.GRACE_PERIOD_MILLIS)

        coordinator.onResult(granted = true)
        runCurrent()

        assertTrue(trash.completed.isEmpty())
    }

    @Test
    fun `leaving drops a request nobody launched`() = runTest {
        val coordinator = coordinator()
        leaveAndReturn(coordinator, AutoEmptyPolicy.GRACE_PERIOD_MILLIS)

        coordinator.onBackground()

        assertNull(coordinator.pending.value)
    }

    @Test
    fun `leaving while the bin is re-read publishes nothing`() = runTest {
        val gate = CompletableDeferred<Unit>()
        trash.onRequestAutoEmpty = { gate.await() }
        val coordinator = coordinator()
        leaveAndReturn(coordinator, AutoEmptyPolicy.GRACE_PERIOD_MILLIS)

        coordinator.onBackground()
        gate.complete(Unit)
        runCurrent()

        assertNull(coordinator.pending.value)
    }
}
