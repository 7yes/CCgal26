package com.syes.mgalery.data.trash

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.syes.mgalery.domain.model.ConsentKind
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.testing.FakeAutoEmptyRepository
import com.syes.mgalery.domain.testing.FakeConsentRequest
import com.syes.mgalery.domain.testing.FakeMediaAccessRepository
import com.syes.mgalery.domain.testing.FakeTrashRepository
import com.syes.mgalery.domain.testing.mediaItem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AutoEmptyWorkerTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val access = FakeMediaAccessRepository(canManage = true)
    private val autoEmpty = FakeAutoEmptyRepository().apply { stored = 1L }
    private val trash = FakeTrashRepository().apply {
        trashed.value = listOf(mediaItem(1), mediaItem(2))
        trashedByVeil += 1L
    }
    private val sent = mutableListOf<ConsentRequest>()

    /** When false, the system refuses to send the request. */
    private var launches = true

    /** When true, sending deletes what was asked (what MediaStore does with MANAGE_MEDIA). */
    private var deletes = true
    private val sender = SilentConsentSender { request ->
        sent += request
        if (launches && deletes) {
            trash.trashed.value =
                trash.trashed.value.filterNot { it.id in request.mediaIds }
        }
        launches
    }

    private fun worker(runAttemptCount: Int = 0) =
        TestListenableWorkerBuilder<AutoEmptyWorker>(context)
            .setRunAttemptCount(runAttemptCount)
            .setWorkerFactory(
                object : WorkerFactory() {
                    override fun createWorker(
                        appContext: Context,
                        workerClassName: String,
                        workerParameters: WorkerParameters,
                    ) = AutoEmptyWorker(
                        appContext,
                        workerParameters,
                        access,
                        trash,
                        autoEmpty,
                        sender,
                    )
                },
            )
            .build()

    @Test
    fun `without media management it leaves the job to the next open`() = runTest {
        access.canManage = false

        assertEquals(ListenableWorker.Result.success(), worker().doWork())
        assertTrue(sent.isEmpty())
        assertEquals(1L, autoEmpty.stored)
    }

    @Test
    fun `deletes only what Veil trashed, then forgets when Veil left`() = runTest {
        assertEquals(ListenableWorker.Result.success(), worker().doWork())

        assertEquals(listOf(FakeConsentRequest(ConsentKind.DELETE, listOf(1L))), sent)
        assertEquals(
            FakeConsentRequest(ConsentKind.DELETE, listOf(1L)) to true,
            trash.completed.single(),
        )
        assertNull(autoEmpty.stored)
    }

    @Test
    fun `retries while the pictures are still there`() = runTest {
        deletes = false

        assertEquals(ListenableWorker.Result.retry(), worker().doWork())
        assertEquals(1L, autoEmpty.stored)
    }

    @Test
    fun `a refused send retries and keeps when Veil left`() = runTest {
        launches = false

        assertEquals(ListenableWorker.Result.retry(), worker().doWork())
        assertTrue(trash.completed.isEmpty())
        assertEquals(1L, autoEmpty.stored)
    }

    @Test
    fun `gives up after the last attempt and leaves the job to the next open`() = runTest {
        assertEquals(ListenableWorker.Result.success(), worker(runAttemptCount = 3).doWork())
        assertTrue(sent.isEmpty())
        assertEquals(1L, autoEmpty.stored)
    }

    @Test
    fun `nothing to empty just forgets when Veil left`() = runTest {
        trash.trashedByVeil.clear()

        assertEquals(ListenableWorker.Result.success(), worker().doWork())
        assertTrue(sent.isEmpty())
        assertNull(autoEmpty.stored)
    }
}
