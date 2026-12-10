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
