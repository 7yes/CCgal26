package com.syes.mgalery.core.sync

import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.usecase.media.ObserveMediaChanges
import com.syes.mgalery.domain.usecase.media.SyncMedia
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MediaSyncObserverTest {

    private val media = FakeMediaRepository()

    private fun TestScope.observer() =
        MediaSyncObserver(SyncMedia(media), ObserveMediaChanges(media), backgroundScope)

    @Test
    fun `syncs when the app comes to the foreground`() = runTest {
        observer().start()
        runCurrent()

        assertEquals(1, media.syncCount)
    }

    @Test
    fun `a MediaStore change syncs again after the debounce`() = runTest {
        observer().start()
        runCurrent()

        media.changes.emit(Unit)
        advanceTimeBy(501)
        runCurrent()

        assertEquals(2, media.syncCount)
    }

    @Test
    fun `stop stops listening for MediaStore changes`() = runTest {
        val observer = observer()
        observer.start()
        runCurrent()

        observer.stop()
        media.changes.emit(Unit)
        advanceTimeBy(501)
        runCurrent()

        assertEquals(1, media.syncCount)
    }

    @Test
    fun `coming back while a sync runs doesn't start a parallel one`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var running = 0
        var peak = 0
        media.onSync = {
            running++
            peak = maxOf(peak, running)
            try {
                gate.await()
            } finally {
                running--
            }
        }
        val observer = observer()
        observer.start()
        runCurrent()
        observer.stop()
        observer.start()
        runCurrent()

        gate.complete(Unit)
        runCurrent()

        assertEquals(1, peak)
        assertEquals(2, media.syncCount)
    }

    @Test
    fun `a change that arrives during a sync syncs again afterwards`() = runTest {
        val gate = CompletableDeferred<Unit>()
        media.onSync = { if (media.syncCount == 0) gate.await() }
        observer().start()
        runCurrent()

        media.changes.emit(Unit)
        advanceTimeBy(501)
        runCurrent()
        gate.complete(Unit)
        runCurrent()

        assertEquals(2, media.syncCount)
    }

    @Test
    fun `a failing sync doesn't stop later ones`() = runTest {
        var failed = false
        media.onSync = {
            if (!failed) {
                failed = true
                error("boom")
            }
        }
        observer().start()
        runCurrent()

        media.changes.emit(Unit)
        advanceTimeBy(501)
        runCurrent()

        assertEquals(1, media.syncCount)
    }

    @Test
    fun `leaving the app doesn't cancel a sync in progress`() = runTest {
        val gate = CompletableDeferred<Unit>()
        media.onSync = { gate.await() }
        val observer = observer()
        observer.start()
        runCurrent()

        observer.stop()
        gate.complete(Unit)
        runCurrent()

        assertEquals(1, media.syncCount)
    }
}
