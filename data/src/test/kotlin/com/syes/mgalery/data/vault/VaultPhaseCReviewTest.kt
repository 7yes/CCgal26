package com.syes.mgalery.data.vault

import android.app.Notification
import android.app.NotificationManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.syes.mgalery.data.db.TagEntity
import com.syes.mgalery.data.db.VaultItemEntity
import com.syes.mgalery.data.db.VaultItemState
import com.syes.mgalery.data.db.VaultJobState
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaRow
import com.syes.mgalery.data.trash.SilentConsentSender
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.model.VaultMoveOutOutcome
import java.io.IOException
import java.util.concurrent.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** Regression tests of the Phase C review (data loss, cancellation, exceptions, lifecycle). */
@RunWith(RobolectricTestRunner::class)
class VaultPhaseCReviewTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var db: VeilDatabase
    private lateinit var h: MoverHarness
    private val bytes = randomBytes(20_000, 77)

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        h = MoverHarness(tmp.root, db)
    }

    @After
    fun tearDown() = db.close()

    private var privateTag: Long? = null

    /** ENCRYPTED, original indexed AND in MediaStore. */
    private suspend fun givenEncrypted(
        originalId: Long = 1,
        trashed: Boolean = false,
        // Only a private item has its original offered for deletion.
        private: Boolean = true,
    ): Long {
        h.givenOriginal(originalId, bytes)
        h.source.add(mediaRow(originalId, size = bytes.size.toLong()))
        val vaultId = h.enqueue(originalId).vaultId
        check(h.mover.moveIn(originalId) is MoveInResult.Committed)
        if (private) {
            val tag = privateTag ?: db.tagDao().insert(
                TagEntity(name = "Vaulted", isPrivate = true, isBuiltIn = false),
            ).also { privateTag = it }
            db.tagDao().assign(listOf(vaultId), listOf(tag))
        }
        if (trashed) {
            // Another app puts the original in the system bin.
            h.source.add(mediaRow(originalId, size = bytes.size.toLong(), isTrashed = true))
            db.openHelper.writableDatabase.execSQL("UPDATE media SET isTrashed = 1 WHERE id = 1")
        }
        return vaultId
    }

    // --- 1. a cancellation after finishRestore must not delete the restored file

    @Test
    fun `a cancellation after finishRestore keeps the restored file`() = runBlocking {
        val vaultId = h.givenSecured(1, bytes)
        h.dao.beginRestore(vaultId)
        h.outHook = { if (it == MoveOutStep.FINISHED) throw CancellationException("late") }

        h.mover.moveOut(vaultId)

        val live = h.writer.liveRows.single()
        assertTrue(live.published)
        assertNotNull(h.mediaDao.get(live.pending.id))
        assertNull(h.dao.item(vaultId))
        assertTrue(h.noFiles())
    }

    // --- 2. a cancellation after commitMoveIn must not delete the committed files

    @Test
    fun `a cancellation after commitMoveIn keeps the committed files`() = runBlocking {
        h.givenOriginal(1, bytes)
        val vaultId = h.enqueue(1).vaultId
        h.hook = { if (it == MoveStep.DB_COMMITTED) throw CancellationException("late") }

        h.mover.moveIn(1)

        val item = checkNotNull(h.dao.item(vaultId))
        assertTrue(h.storage.itemFile(item.fileName).exists())
        assertEquals(VaultItemState.ENCRYPTED, item.state)
        assertTrue(h.cipher.verify(h.storage.itemFile(item.fileName), vaultId, h.sealedOf(bytes)))
    }

    // --- 3. a trashed original is no copy

    @Test
    fun `an ENCRYPTED item whose original sits in the bin is restored, not cancelled`() =
        runBlocking {
            val vaultId = givenEncrypted(trashed = true, private = false)
            val repo = RoomVaultRepository(h.dao, h.storage, FakeVaultMoveScheduler(), h.originals)

            repo.enqueueMoveOut(listOf(vaultId))

            val item = checkNotNull(h.dao.item(vaultId))
            assertEquals(VaultItemState.RESTORING, item.state)
            assertTrue(h.storage.itemFile(item.fileName).exists())
        }

    // --- 6. non-I/O exceptions are failures, never a job stuck RUNNING

    @Test
    fun `a SecurityException from the original fails the job as unavailable`() = runBlocking {
        h.givenOriginal(1, bytes)
        h.enqueue(1)
        h.reader.failure = SecurityException("partial grant")

        val result = runCatching { h.mover.moveIn(1) }.getOrNull()

        assertEquals(MoveInResult.Failed(MoveFailure.ORIGINAL_UNAVAILABLE, false), result)
        assertEquals(VaultJobState.FAILED, h.dao.job(1)?.state)
        assertTrue(h.noFiles())
    }

    @Test
    fun `a runtime failure while copying fails the job as an I-O error`() = runBlocking {
        h.givenOriginal(1, bytes)
        h.enqueue(1)
        h.reader.failure = IllegalStateException("provider died")

        val result = runCatching { h.mover.moveIn(1) }.getOrNull()

        assertEquals(MoveInResult.Failed(MoveFailure.IO_ERROR, true), result)
        assertEquals(VaultJobState.FAILED, h.dao.job(1)?.state)
        assertTrue(h.noFiles())
    }

    @Test
    fun `a runtime failure while restoring fails the attempt and keeps the vault copy`() =
        runBlocking {
            val vaultId = h.givenSecured(1, bytes)
            h.dao.beginRestore(vaultId)
            h.writer.onWrite = { throw IllegalStateException("provider died") }

            val result = h.mover.moveOut(vaultId)

            assertEquals(MoveOutResult.Failed(RestoreFailure.IO_ERROR, true), result)
            assertEquals(VaultItemState.RESTORING, h.dao.item(vaultId)?.state)
            assertTrue(h.writer.liveRows.isEmpty())
        }

    @Test
    fun `a RUNNING job at the attempt limit is not runnable and turns FAILED`() = runBlocking {
        h.givenOriginal(1, bytes)
        h.enqueue(1)
        h.dao.startAttempt(1, "ghost", h.now)
        db.openHelper.writableDatabase.execSQL("UPDATE vault_job SET attempts = 5")

        assertTrue(h.dao.runnableJobs().isEmpty())
        assertFalse(h.dao.hasRunnableJobs())
        h.dao.failExhaustedRunning(h.now)

        assertEquals(VaultJobState.FAILED, h.dao.job(1)?.state)
    }

    @Test
    fun `the worker turns an exhausted RUNNING job into FAILED instead of copying again`() =
        runBlocking {
            h.givenOriginal(1, bytes)
            h.enqueue(1)
            h.dao.startAttempt(1, "ghost", h.now)
            db.openHelper.writableDatabase.execSQL("UPDATE vault_job SET attempts = 5")

            worker(realOriginals()) { false }.doWork()

            assertEquals(VaultJobState.FAILED, h.dao.job(1)?.state)
            assertEquals(0, h.reader.opens)
        }

    // --- 2. never delete an original whose encrypted copy cannot be trusted

    private fun realOriginals() = VaultOriginals(
        h.dao,
        h.mediaDao,
        h.syncer,
        h.consents,
        h.storage,
        h.cipher,
        h.keys,
    )

    private suspend fun assertNotRequestedAfter(damage: suspend (VaultItemEntity) -> Unit) {
        val vaultId = givenEncrypted()
        damage(checkNotNull(h.dao.item(vaultId)))

        assertNull(realOriginals().request())

        assertEquals(VaultItemState.ENCRYPTED, h.dao.item(vaultId)?.state)
        assertNotNull(h.mediaDao.get(1))
    }

    @Test
    fun `an intact copy lets the original be requested`() = runBlocking {
        givenEncrypted()

        assertEquals(listOf(1L), realOriginals().request()?.mediaIds)
    }

    @Test
    fun `a missing item file keeps the original`() = runBlocking {
        assertNotRequestedAfter { h.storage.itemFile(it.fileName).delete() }
    }

    @Test
    fun `a missing thumbnail file keeps the original`() = runBlocking {
        assertNotRequestedAfter { h.storage.thumbFile(checkNotNull(it.thumbName)).delete() }
    }

    @Test
    fun `a copy that does not authenticate keeps the original`() = runBlocking {
        assertNotRequestedAfter {
            val file = h.storage.itemFile(it.fileName)
            file.writeBytes(randomBytes(file.length().toInt(), 9))
        }
    }

    @Test
    fun `a copy whose size is not the vault row's keeps the original`() = runBlocking {
        assertNotRequestedAfter {
            db.openHelper.writableDatabase
                .execSQL("UPDATE media SET size = size + 1 WHERE id = ${it.mediaId}")
        }
    }

    @Test
    fun `missing keys keep the original`() = runBlocking {
        assertNotRequestedAfter { h.keys.keysExist = false }
    }

    // --- 4. the lifecycle lock and the in-flight registry

    private fun worker(originals: VaultOriginals, send: suspend (ConsentRequest) -> Boolean) =
        TestListenableWorkerBuilder<VaultMoveWorker>(
            ApplicationProvider.getApplicationContext<Context>(),
        ).setWorkerFactory(
            object : WorkerFactory() {
                override fun createWorker(
                    appContext: Context,
                    workerClassName: String,
                    workerParameters: WorkerParameters,
                ): ListenableWorker = VaultMoveWorker(
                    appContext,
                    workerParameters,
                    h.dao,
                    h.mover,
                    originals,
                    SilentConsentSender { send(it) },
                    h.access,
                    RoomVaultSweeper(h.dao, h.storage),
                    h.reader,
                    { VaultMoveOutOutcome(0) },
                )
            },
        ).build()

    @Test
    fun `a move-out racing the silent deletion never loses both copies`() = runBlocking {
        val vaultId = givenEncrypted()
        h.access.canManage = true
        val real = realOriginals()
        val repo = RoomVaultRepository(h.dao, h.storage, FakeVaultMoveScheduler(), real)
        var racing: Deferred<VaultMoveOutOutcome>? = null

        worker(real) { request ->
            racing = CoroutineScope(Dispatchers.Default).async {
                repo.enqueueMoveOut(listOf(vaultId))
            }
            // The lifecycle lock keeps the move-out waiting until the deletion is done.
            withTimeoutOrNull(300) { racing?.await() }
            request.mediaIds.forEach { h.source.remove(it) }
            true
        }.doWork()
        val outcome = checkNotNull(racing).await()

        assertEquals(1, outcome.handled)
        val item = checkNotNull(h.dao.item(vaultId))
        assertTrue(h.storage.itemFile(item.fileName).exists())
        assertNull(h.mediaDao.get(1))
    }

    @Test
    fun `an open consent dialog defers the move-out of its items`() = runBlocking {
        val vaultId = givenEncrypted()
        val real = realOriginals()
        val repo = RoomVaultRepository(h.dao, h.storage, FakeVaultMoveScheduler(), real)
        val request = checkNotNull(real.request())

        val deferred = repo.enqueueMoveOut(listOf(vaultId))

        assertEquals(VaultMoveOutOutcome(handled = 0, deferred = 1), deferred)
        val item = checkNotNull(h.dao.item(vaultId))
        assertEquals(VaultItemState.ENCRYPTED, item.state)
        assertTrue(h.storage.itemFile(item.fileName).exists())

        // Denied: the request is over, the move-out goes through (the original was kept).
        real.complete(request, granted = false)
        assertEquals(VaultMoveOutOutcome(handled = 1), repo.enqueueMoveOut(listOf(vaultId)))
        assertNull(h.dao.item(vaultId))
    }

    @Test
    fun `a dialog nobody answers stops deferring after ten minutes`() = runBlocking {
        val vaultId = givenEncrypted()
        var now = 1_000L
        val real = VaultOriginals(
            h.dao,
            h.mediaDao,
            h.syncer,
            h.consents,
            VaultLifecycleLock(),
            { now },
            { true },
        )
        val repo = RoomVaultRepository(h.dao, h.storage, FakeVaultMoveScheduler(), real)
        checkNotNull(real.request())
        assertEquals(1, repo.enqueueMoveOut(listOf(vaultId)).deferred)

        now += VaultOriginals.IN_FLIGHT_TTL_MS + 1

        assertEquals(VaultMoveOutOutcome(handled = 1), repo.enqueueMoveOut(listOf(vaultId)))
    }

    // --- 5. a private tag put on a RESTORING row is never dropped

    @Test
    fun `a private tag on a restoring row re-secures the item before anything is written`() =
        runBlocking {
            val vaultId = h.givenSecured(1, bytes)
            h.dao.beginRestore(vaultId)
            db.tagDao().assign(listOf(vaultId), listOf(1))

            val result = h.mover.moveOut(vaultId)

            assertEquals(MoveOutResult.ReSecured, result)
            val item = checkNotNull(h.dao.item(vaultId))
            assertEquals(VaultItemState.SECURED, item.state)
            assertTrue(h.writer.inserted.isEmpty())
            assertTrue(h.storage.itemFile(item.fileName).exists())
        }

    @Test
    fun `a private tag arriving while the file is restored removes the restored file`() =
        runBlocking {
            val vaultId = h.givenSecured(1, bytes)
            h.dao.beginRestore(vaultId)
            h.outHook = {
                if (it == MoveOutStep.INDEXED) {
                    runBlocking { db.tagDao().assign(listOf(vaultId), listOf(1)) }
                }
            }

            val result = h.mover.moveOut(vaultId)

            assertEquals(MoveOutResult.ReSecured, result)
            val item = checkNotNull(h.dao.item(vaultId))
            assertEquals(VaultItemState.SECURED, item.state)
            assertNull(item.restoreUri)
            assertEquals(0, item.restoreAttempts)
            // The published file and its index row are gone, the encrypted copy and tags stay.
            assertTrue(h.writer.liveRows.isEmpty())
            assertTrue(h.mediaDao.idsIn("external_primary").isEmpty())
            assertTrue(h.storage.itemFile(item.fileName).exists())
            assertEquals(
                listOf(1L),
                db.tagDao().tagsOf(vaultId, true, true).first().map { it.id },
            )
        }

    @Test
    fun `a failing delete of the restored file keeps the item RESTORING`() = runBlocking {
        val vaultId = h.givenSecured(1, bytes)
        h.dao.beginRestore(vaultId)
        h.outHook = {
            if (it == MoveOutStep.INDEXED) {
                runBlocking { db.tagDao().assign(listOf(vaultId), listOf(1)) }
            }
        }
        val inner = h.writer
        inner.deleteFails = true

        val result = h.mover.moveOut(vaultId)

        assertTrue("$result", result is MoveOutResult.Failed)
        assertEquals(VaultItemState.RESTORING, h.dao.item(vaultId)?.state)
    }

    // --- 7. an explicit move-out request gives a stuck restore fresh attempts

    @Test
    fun `asking again for a RESTORING item resets its attempts`() = runBlocking {
        val vaultId = h.givenSecured(1, bytes)
        h.dao.beginRestore(vaultId)
        repeat(5) { h.dao.recordRestoreFailure(vaultId, "IO_ERROR") }
        assertTrue(h.dao.runnableRestores(5).isEmpty())
        val repo = RoomVaultRepository(h.dao, h.storage, FakeVaultMoveScheduler(), h.originals)

        assertEquals(1, repo.enqueueMoveOut(listOf(vaultId)).handled)

        val item = checkNotNull(h.dao.item(vaultId))
        assertEquals(0, item.restoreAttempts)
        assertNull(item.lastError)
        assertEquals(1, h.dao.runnableRestores(5).size)
    }

    // --- 8. the notification stays off the lock screen

    @Test
    fun `the vault notification and its channel are secret on the lock screen`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        val notification = VaultNotifications(context).build(1, 3)

        assertEquals(Notification.VISIBILITY_SECRET, notification.visibility)
        val channel = context.getSystemService(NotificationManager::class.java)
            .getNotificationChannel(VAULT_CHANNEL_ID)
        assertEquals(Notification.VISIBILITY_SECRET, channel.lockscreenVisibility)
    }

    // --- 9. DATE_TAKEN

    private suspend fun restoreWithDate(taken: Long?): Long {
        h.givenOriginal(1, bytes)
        db.openHelper.writableDatabase.execSQL(
            "UPDATE media SET dateTaken = ${taken ?: "NULL"} WHERE id = 1",
        )
        h.enqueue(1)
        check(h.mover.moveIn(1) is MoveInResult.Committed)
        h.dao.completeOriginalRemoval(1)
        val vaultId = checkNotNull(h.dao.jobs().firstOrNull()?.vaultId ?: -1L)
        h.dao.beginRestore(vaultId)
        return vaultId
    }

    @Test
    fun `the original date is asked again after publish when the provider dropped it`() =
        runBlocking {
            h.writer.dropsDateOnPublish = true
            val vaultId = restoreWithDate(1_234L)

            val restored = h.mover.moveOut(vaultId) as MoveOutResult.Restored

            assertEquals(listOf(1_234L), h.writer.dateRequests)
            assertEquals(1_234L, h.mediaDao.get(restored.newMediaId)?.dateTaken)
            assertEquals(DateRestore.RESTORED, restored.dateRestored)
        }

    @Test
    fun `a provider that ignores the date update does not fail the restore`() = runBlocking {
        h.writer.dropsDateOnPublish = true
        h.writer.acceptsDateUpdates = false
        val vaultId = restoreWithDate(1_234L)

        val restored = h.mover.moveOut(vaultId) as MoveOutResult.Restored

        assertNull(h.mediaDao.get(restored.newMediaId)?.dateTaken)
        assertEquals(DateRestore.IGNORED, restored.dateRestored)
    }

    @Test
    fun `an original without a date never gets a made-up one`() = runBlocking {
        val vaultId = restoreWithDate(null)

        val restored = h.mover.moveOut(vaultId) as MoveOutResult.Restored

        assertNull(h.writer.inserted.single().spec.takenAtMillis)
        assertTrue(h.writer.dateRequests.isEmpty())
        assertEquals(DateRestore.NOT_NEEDED, restored.dateRestored)
    }

    // --- 10. no silent redacted copy

    @Test
    fun `without the location permission the original is not copied and the job waits`() =
        runBlocking {
            h.givenOriginal(1, bytes)
            h.enqueue(1)
            h.reader.failure = LocationAccessNeededException()

            val result = h.mover.moveIn(1)

            assertEquals(MoveInResult.Failed(MoveFailure.LOCATION_ACCESS_NEEDED, true), result)
            val job = checkNotNull(h.dao.job(1))
            assertEquals(VaultJobState.QUEUED, job.state)
            assertEquals(0, job.attempts)
            assertTrue(h.noFiles())
        }

    @Test
    fun `waiting for the location permission never exhausts the retries`() = runBlocking {
        h.givenOriginal(1, bytes)
        h.enqueue(1)
        h.reader.failure = LocationAccessNeededException()

        repeat(8) { worker(realOriginals()) { false }.doWork() }

        assertEquals(VaultJobState.QUEUED, h.dao.job(1)?.state)
        h.reader.failure = null
        worker(realOriginals()) { false }.doWork()
        assertNull(h.dao.job(1))
    }

    @Test
    fun `the Android reader refuses without the permission and has no silent fallback`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val uri = "content://media/external/images/media/1"

        assertThrows(LocationAccessNeededException::class.java) {
            AndroidOriginalReader(context) { false }.open(uri)
        }
        // With the permission a refusal is an I/O failure, never the redacted plain URI.
        assertThrows(IOException::class.java) { AndroidOriginalReader(context) { true }.open(uri) }
    }

    // --- 12. fresh index, retry of a stale size, fsync

    @Test
    fun `a request is built from a fresh index`() = runBlocking {
        val vaultId = givenEncrypted()
        // The original vanished from MediaStore behind the index.
        h.source.remove(1)

        assertNull(realOriginals().request())

        assertEquals(VaultItemState.SECURED, h.dao.item(vaultId)?.state)
    }

    @Test
    fun `secureVanishedOriginals secures what is gone without building a request`() = runBlocking {
        val gone = givenEncrypted(1)
        val kept = givenEncrypted(2)
        h.source.remove(1)
        val real = realOriginals()

        assertEquals(1, real.secureVanishedOriginals())

        assertEquals(VaultItemState.SECURED, h.dao.item(gone)?.state)
        assertEquals(VaultItemState.ENCRYPTED, h.dao.item(kept)?.state)
        assertTrue(h.consents.created.isEmpty())
    }

    @Test
    fun `a stale indexed size is refreshed once instead of failing for good`() = runBlocking {
        h.givenOriginal(1, bytes)
        val edited = randomBytes(bytes.size + 5, 3)
        h.reader.bytes[h.reader.bytes.keys.single()] = edited
        h.source.add(mediaRow(1, size = edited.size.toLong()))
        h.enqueue(1)

        val result = h.mover.moveIn(1)

        assertTrue("$result", result is MoveInResult.Committed)
        assertEquals(edited.size.toLong(), h.mediaDao.get(1)?.size)
    }

    @Test
    fun `a size that stays wrong after the refresh is a permanent failure`() = runBlocking {
        h.givenOriginal(1, bytes)
        h.reader.bytes[h.reader.bytes.keys.single()] = randomBytes(bytes.size + 5, 3)
        h.source.add(mediaRow(1, size = bytes.size.toLong()))
        h.enqueue(1)

        assertEquals(
            MoveInResult.Failed(MoveFailure.ORIGINAL_CHANGED, false),
            h.mover.moveIn(1),
        )
        assertTrue(h.noFiles())
    }

    @Test
    fun `the restored file is synced to disk before the encrypted copy goes`() = runBlocking {
        val vaultId = h.givenSecured(1, bytes)
        h.dao.beginRestore(vaultId)

        assertTrue(h.mover.moveOut(vaultId) is MoveOutResult.Restored)

        assertTrue(h.writer.liveRows.single().synced)
    }

    @Test
    fun `a failing sync keeps the encrypted copy and removes the restored file`() = runBlocking {
        val vaultId = h.givenSecured(1, bytes)
        h.dao.beginRestore(vaultId)
        h.writer.failSync = true

        val result = h.mover.moveOut(vaultId)

        assertEquals(MoveOutResult.Failed(RestoreFailure.IO_ERROR, true), result)
        assertTrue(h.writer.liveRows.isEmpty())
        assertEquals(VaultItemState.RESTORING, h.dao.item(vaultId)?.state)
        assertTrue(h.storage.itemFile(checkNotNull(h.dao.item(vaultId)).fileName).exists())
    }

    // --- 14. the sweep

    @Test
    fun `the sweeper removes stray old files and keeps everything the database knows`() =
        runBlocking {
            val vaultId = h.givenSecured(1, bytes)
            val item = checkNotNull(h.dao.item(vaultId))
            val old = System.currentTimeMillis() - 3L * 24 * 60 * 60 * 1000
            val strayName = "0123456789abcdef0123456789abcdef"
            val stray = h.storage.itemFile(strayName).apply { writeBytes(byteArrayOf(1)) }
            val strayTmp = h.storage.tmpFile(strayName).apply {
                parentFile?.mkdirs()
                writeBytes(byteArrayOf(1))
            }
            listOf(stray, strayTmp, h.storage.itemFile(item.fileName)).forEach {
                it.setLastModified(old)
            }

            RoomVaultSweeper(h.dao, h.storage).sweepQuietly()

            assertFalse(stray.exists())
            assertFalse(strayTmp.exists())
            assertTrue(h.storage.itemFile(item.fileName).exists())
            assertTrue(
                h.cipher.verify(h.storage.itemFile(item.fileName), vaultId, h.sealedOf(bytes)),
            )
        }

    // --- Round 2. A: the request holds the lifecycle lock for its whole build

    @Test
    fun `a move-out cannot slip in while a request is still being built`() = runBlocking {
        val vaultId = givenEncrypted()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val real = VaultOriginals(
            h.dao,
            h.mediaDao,
            h.syncer,
            h.consents,
            VaultLifecycleLock(),
            System::currentTimeMillis,
        ) {
            // The slow part of the build (the integrity reads): the move-out interleaves here.
            entered.complete(Unit)
            release.await()
            true
        }
        val repo = RoomVaultRepository(h.dao, h.storage, FakeVaultMoveScheduler(), real)
        val scope = CoroutineScope(Dispatchers.Default)
        val requesting = scope.async { real.request() }
        entered.await()

        val racing = scope.async { repo.enqueueMoveOut(listOf(vaultId)) }
        withTimeoutOrNull(300) { racing.await() }
        release.complete(Unit)

        assertNotNull(requesting.await())
        assertEquals(1, racing.await().deferred)
        val item = checkNotNull(h.dao.item(vaultId))
        assertTrue(h.storage.itemFile(item.fileName).exists())
    }

    // --- Round 2. B: a missing location permission is quiet, visible and resumable

    private fun notification() = shadowOf(
        ApplicationProvider.getApplicationContext<Context>()
            .getSystemService(NotificationManager::class.java),
    ).getNotification(VAULT_NOTIFICATION_ID)

    @Test
    fun `without the permission a pass shows nothing, burns nothing and asks for no retry`() =
        runBlocking {
            h.givenOriginal(1, bytes)
            h.enqueue(1)
            h.reader.canRead = false

            val result = worker(realOriginals()) { false }.doWork()

            assertEquals(ListenableWorker.Result.success(), result)
            assertNull(notification())
            assertEquals(0, h.reader.opens)
            val job = checkNotNull(h.dao.job(1))
            assertEquals(VaultJobState.QUEUED, job.state)
            assertEquals(0, job.attempts)
        }

    @Test
    fun `a permission revoked mid-run ends the pass without a retry and shows in the overview`() =
        runBlocking {
            h.givenOriginal(1, bytes)
            h.givenOriginal(2, bytes)
            h.enqueue(1)
            h.enqueue(2)
            h.reader.failure = LocationAccessNeededException()
            val repo = RoomVaultRepository(h.dao, h.storage, FakeVaultMoveScheduler(), h.originals)

            val result = worker(realOriginals()) { false }.doWork()

            assertEquals(ListenableWorker.Result.success(), result)
            // Only the first job was tried: the pass stopped asking.
            assertEquals(1, h.reader.opens)
            assertEquals(
                setOf(MoveFailure.LOCATION_ACCESS_NEEDED.name),
                h.dao.jobs().mapNotNull { it.lastError }.toSet(),
            )
            assertTrue(h.dao.jobs().all { it.state == VaultJobState.QUEUED && it.attempts == 0 })
            val overview = repo.observeOverview().first()
            assertEquals(1, overview.needsLocationAccess)
            assertTrue(overview.needsAttention >= 1)

            // Once the permission is back the next pass moves everything.
            h.reader.failure = null
            h.reader.canRead = true
            assertEquals(
                ListenableWorker.Result.success(),
                worker(realOriginals()) {
                    false
                }.doWork(),
            )
            assertTrue(h.dao.jobs().isEmpty())
            assertEquals(0, repo.observeOverview().first().needsLocationAccess)
        }

    // --- Round 2. C: the last check is right before the publish

    @Test
    fun `a private tag added before the publish keeps the file unpublished`() = runBlocking {
        val vaultId = h.givenSecured(1, bytes)
        h.dao.beginRestore(vaultId)
        h.outHook = {
            if (it == MoveOutStep.VERIFIED) {
                runBlocking { db.tagDao().assign(listOf(vaultId), listOf(1)) }
            }
        }

        val result = h.mover.moveOut(vaultId)

        assertEquals(MoveOutResult.ReSecured, result)
        assertTrue("published for a moment", h.writer.publishes.isEmpty())
        assertTrue(h.writer.liveRows.isEmpty())
        assertEquals(VaultItemState.SECURED, h.dao.item(vaultId)?.state)
    }

    // --- Round 2. D: what the provider did with DATE_TAKEN is reported

    @Test
    fun `a provider that keeps the date needs no restore`() = runBlocking {
        val vaultId = restoreWithDate(1_234L)

        val restored = h.mover.moveOut(vaultId) as MoveOutResult.Restored

        assertEquals(DateRestore.NOT_NEEDED, restored.dateRestored)
    }

    // --- Round 2. E

    @Test
    fun `a security exception from MediaStore reaches the mover unchanged`() {
        Robolectric.setupContentProvider(ThrowingMediaProvider::class.java, "media")
        val context = ApplicationProvider.getApplicationContext<Context>()

        assertThrows(SecurityException::class.java) {
            AndroidOriginalReader(context) { true }.open("content://media/external/images/media/1")
        }
    }

    @Test
    fun `discarding a published restore never asks MediaStore`() = runBlocking {
        val vaultId = h.givenSecured(1, bytes)
        h.dao.beginRestore(vaultId)
        var scansAtIndexed = -1
        h.outHook = {
            if (it == MoveOutStep.INDEXED) {
                scansAtIndexed = h.source.scannedIds.size
                throw IllegalStateException("provider died")
            }
        }

        val result = h.mover.moveOut(vaultId)

        assertEquals(MoveOutResult.Failed(RestoreFailure.IO_ERROR, true), result)
        assertEquals(scansAtIndexed, h.source.scannedIds.size)
        assertTrue(h.writer.liveRows.isEmpty())
        assertTrue(h.mediaDao.idsIn("external_primary").isEmpty())
    }
}

/** A MediaStore that refuses every file with a SecurityException (a grant that does not cover it). */
class ThrowingMediaProvider : ContentProvider() {
    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
        throw SecurityException("no grant")

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ) = 0
}
