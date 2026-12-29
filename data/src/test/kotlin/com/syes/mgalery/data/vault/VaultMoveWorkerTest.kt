package com.syes.mgalery.data.vault

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.test.core.app.ApplicationProvider
import androidx.work.ForegroundUpdater
import androidx.work.ListenableWorker
import androidx.work.ListenableWorker.Result
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.syes.mgalery.data.db.TagEntity
import com.syes.mgalery.data.db.VaultItemState
import com.syes.mgalery.data.db.VaultJobState
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaRow
import com.syes.mgalery.data.trash.SilentConsentSender
import com.syes.mgalery.domain.model.ConsentKind
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.model.VaultMoveOutOutcome
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class VaultMoveWorkerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: VeilDatabase
    private lateinit var h: MoverHarness
    private var updater: ForegroundUpdater? = null
    private val bytes = randomBytes(80_000, 11)
    private val sent = mutableListOf<ConsentRequest>()
    private var sends = true
    private val sender = SilentConsentSender { request ->
        sent += request
        if (sends) request.mediaIds.forEach { h.source.remove(it) }
        sends
    }

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        h = MoverHarness(tmp.root, db)
    }

    @After
    fun tearDown() = db.close()

    /** Most tests commit items without a private tag: the real reconcile would restore them. */
    private var reconciler = VaultReconciler { VaultMoveOutOutcome(0) }

    private fun worker(): VaultMoveWorker {
        val builder = TestListenableWorkerBuilder<VaultMoveWorker>(context)
            .setWorkerFactory(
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
                        h.originals,
                        sender,
                        h.access,
                        RoomVaultSweeper(h.dao, h.storage),
                        h.reader,
                        reconciler,
                    )
                },
            )
        updater?.let { builder.setForegroundUpdater(it) }
        return builder.build()
    }

    private suspend fun run(): Result = worker().doWork()

    private var privateTag: Long? = null

    /** Private originals (the user's private tag is on them), queued for the vault. */
    private suspend fun given(vararg ids: Long) = ids.forEach {
        givenBare(it)
        val tag = privateTag ?: db.tagDao().insert(
            TagEntity(name = "Vaulted", isPrivate = true, isBuiltIn = false),
        ).also { id -> privateTag = id }
        db.tagDao().assign(listOf(it), listOf(tag))
        h.enqueue(it)
    }

    /** An original WITHOUT a private tag (it came off while the copy ran), queued. */
    private suspend fun givenBare(id: Long) {
        h.givenOriginal(id, bytes)
        // MediaStore holds it until the (silent) deletion removes it.
        h.source.add(mediaRow(id, size = bytes.size.toLong()))
    }

    private fun notification(): Notification? =
        shadowOf(context.getSystemService(NotificationManager::class.java))
            .getNotification(VAULT_NOTIFICATION_ID)

    private fun Notification.text() = extras.getCharSequence(Notification.EXTRA_TEXT).toString()

    // --- a. The queue

    @Test
    fun `processes every queued job and succeeds`() = runTest {
        given(1, 2, 3)

        assertEquals(Result.success(), run())

        assertTrue(h.dao.jobs().isEmpty())
        assertEquals(3, h.mediaDao.countExisting((-1_000L..-1L).toList()))
        assertTrue(h.names("tmp").isEmpty())
    }

    @Test
    fun `an empty queue succeeds without work`() = runTest {
        assertEquals(Result.success(), run())

        assertEquals(0, h.keys.streamingCalls)
        assertEquals(0, h.reader.opens)
    }

    @Test
    fun `resumes a RUNNING job left by a crash`() = runTest {
        given(1, 2)
        h.dao.startAttempt(1, "ghost", h.now)

        assertEquals(Result.success(), run())

        assertTrue(h.dao.jobs().isEmpty())
        assertEquals(2, h.mediaDao.countExisting((-1_000L..-1L).toList()))
    }

    @Test
    fun `picks up a job enqueued while it runs`() = runTest {
        given(1, 2)
        var calls = 0
        h.thumbnails.onMake = {
            if (++calls == 1) {
                runBlocking {
                    h.givenOriginal(3, bytes)
                    h.enqueue(3)
                }
            }
        }

        assertEquals(Result.success(), run())

        assertTrue(h.dao.jobs().isEmpty())
        assertEquals(3, h.mediaDao.countExisting((-1_000L..-1L).toList()))
    }

    // --- b. Retry policy

    @Test
    fun `a retryable failure retries, and after MAX_ATTEMPTS the job stays FAILED`() = runTest {
        val row = h.givenOriginal(1, bytes)
        h.enqueue(1)
        h.reader.bytes.remove(row.uri)

        repeat(VaultMoveWorker.MAX_ATTEMPTS - 1) { n ->
            assertEquals("run ${n + 1}", Result.retry(), run())
            assertEquals(VaultJobState.QUEUED, h.dao.job(1)!!.state)
            assertEquals(n + 1, h.dao.job(1)!!.attempts)
        }
        assertEquals(Result.success(), run())

        val job = h.dao.job(1)!!
        assertEquals(VaultJobState.FAILED, job.state)
        assertEquals(VaultMoveWorker.MAX_ATTEMPTS, job.attempts)
        assertEquals(MoveFailure.IO_ERROR.name, job.lastError)
        assertTrue(h.noFiles())
    }

    @Test
    fun `NO_SPACE retries a bounded number of times too`() = runTest {
        given(1)
        h.space = 0

        repeat(VaultMoveWorker.MAX_ATTEMPTS - 1) { assertEquals(Result.retry(), run()) }
        assertEquals(Result.success(), run())

        assertEquals(VaultJobState.FAILED, h.dao.job(1)!!.state)
    }

    @Test
    fun `a retry does not hot-loop inside one run`() = runTest {
        val row = h.givenOriginal(1, bytes)
        h.enqueue(1)
        h.reader.bytes.remove(row.uri)

        run()

        assertEquals(1, h.reader.opens)
    }

    @Test
    fun `a permanent failure stays FAILED and does not retry`() = runTest {
        given(1)
        h.mediaDao.upsert(listOf(checkNotNull(h.mediaDao.get(1)).copy(isAvailable = false)))

        assertEquals(Result.success(), run())

        val job = h.dao.job(1)!!
        assertEquals(VaultJobState.FAILED, job.state)
        assertEquals(MoveFailure.ORIGINAL_UNAVAILABLE.name, job.lastError)
    }

    @Test
    fun `a permanent failure does not stop the other jobs`() = runTest {
        given(1, 2)
        h.mediaDao.upsert(listOf(checkNotNull(h.mediaDao.get(1)).copy(isAvailable = false)))

        assertEquals(Result.success(), run())

        assertEquals(VaultJobState.FAILED, h.dao.job(1)!!.state)
        assertNull(h.dao.job(2))
    }

    @Test
    fun `KEYS_UNAVAILABLE retries and the next run completes the job`() = runTest {
        given(1)
        h.keys.failStreaming = true

        assertEquals(Result.retry(), run())
        assertEquals(VaultJobState.QUEUED, h.dao.job(1)!!.state)

        h.keys.failStreaming = false
        assertEquals(Result.success(), run())
        assertNull(h.dao.job(1))
    }

    @Test
    fun `KEYS_UNAVAILABLE gives up after MAX_ATTEMPTS`() = runTest {
        given(1)
        h.keys.failStreaming = true

        repeat(VaultMoveWorker.MAX_ATTEMPTS - 1) { assertEquals(Result.retry(), run()) }
        assertEquals(Result.success(), run())

        val job = h.dao.job(1)!!
        assertEquals(VaultJobState.FAILED, job.state)
        assertEquals(MoveFailure.KEYS_UNAVAILABLE.name, job.lastError)
    }

    // --- c. Cooperative stop

    @Test
    fun `cancelling the worker mid-item leaves the job QUEUED and the next run completes it`() =
        runTest {
            given(1)
            lateinit var running: Job
            h.thumbnails.onMake = { running.cancel() }

            running = async(Dispatchers.Default, CoroutineStart.LAZY) { run() }
            running.start()
            running.join()

            val stopped = h.dao.job(1)!!
            assertEquals(VaultJobState.QUEUED, stopped.state)
            assertEquals(0, stopped.attempts)
            assertTrue(h.noFiles())

            h.thumbnails.onMake = null
            assertEquals(Result.success(), run())
            assertNull(h.dao.job(1))
            assertEquals(1, h.mediaDao.countExisting((-1_000L..-1L).toList()))
        }

    // --- e. Deleting the originals silently

    @Test
    fun `with MANAGE_MEDIA the originals of moved items are deleted silently and secured`() =
        runTest {
            h.access.canManage = true
            given(1, 2)

            assertEquals(Result.success(), run())

            assertEquals(1, sent.size)
            assertEquals(ConsentKind.VAULT_ORIGINALS, sent.single().kind)
            assertEquals(setOf(1L, 2L), sent.single().mediaIds.toSet())
            assertEquals(2, h.dao.itemsByState(VaultItemState.SECURED).size)
            assertTrue(h.dao.itemsByState(VaultItemState.ENCRYPTED).isEmpty())
            assertNull(h.mediaDao.get(1))
        }

    @Test
    fun `without MANAGE_MEDIA nothing is sent and the items stay ENCRYPTED`() = runTest {
        h.access.canManage = false
        given(1, 2)

        assertEquals(Result.success(), run())

        assertTrue(sent.isEmpty())
        assertEquals(2, h.dao.itemsByState(VaultItemState.ENCRYPTED).size)
        assertNotNull(h.mediaDao.get(1))
    }

    @Test
    fun `a refused silent send leaves the items ENCRYPTED`() = runTest {
        h.access.canManage = true
        sends = false
        given(1)

        assertEquals(Result.success(), run())

        assertEquals(1, sent.size)
        assertEquals(1, h.dao.itemsByState(VaultItemState.ENCRYPTED).size)
    }

    // --- f. Restores (move-out)

    private suspend fun givenRestoring(vararg originalIds: Long): List<Long> =
        originalIds.map { id ->
            h.givenSecured(id, bytes).also { h.dao.beginRestore(it) }
        }

    private fun tamper(vaultId: Long) {
        val name = runBlocking { checkNotNull(h.dao.item(vaultId)).fileName }
        val file = h.storage.itemFile(name)
        val data = file.readBytes()
        data[data.size / 2] = (data[data.size / 2].toInt() xor 0x55).toByte()
        file.writeBytes(data)
    }

    @Test
    fun `restores every RESTORING item and succeeds`() = runTest {
        val ids = givenRestoring(1, 2, 3)

        assertEquals(Result.success(), run())

        ids.forEach { assertNull(h.dao.item(it)) }
        assertEquals(3, h.writer.liveRows.size)
        assertTrue(h.writer.liveRows.all { it.published && it.bytes.contentEquals(bytes) })
        assertEquals(3, h.mediaDao.idsIn("external_primary").size)
        assertTrue(h.noFiles())
    }

    @Test
    fun `moves in and restores in one run`() = runTest {
        given(1)
        val restoring = givenRestoring(2)

        assertEquals(Result.success(), run())

        assertTrue(h.dao.jobs().isEmpty())
        assertNull(h.dao.item(restoring.single()))
        assertEquals(1, h.writer.liveRows.size)
        assertEquals(1, h.dao.itemsByState(VaultItemState.ENCRYPTED).size)
    }

    @Test
    fun `restores oldest first`() = runTest {
        val first = h.givenSecured(1, bytes)
        h.now = 9_000
        val second = h.givenSecured(2, bytes)
        h.dao.beginRestore(second)
        h.dao.beginRestore(first)

        run()

        assertEquals(
            listOf("IMG_1.jpg", "IMG_2.jpg"),
            h.writer.inserted.map {
                it.spec.displayName
            },
        )
    }

    @Test
    fun `a crashed restore is resumed by the next run`() = runTest {
        val vaultId = givenRestoring(1).single()
        h.crashAtOut(MoveOutStep.PUBLISHED)
        kotlin.runCatching { h.mover.moveOut(vaultId) }
        h.outHook = null
        assertTrue(h.dao.hasRunnableJobs())

        assertEquals(Result.success(), run())

        assertNull(h.dao.item(vaultId))
        assertEquals(1, h.writer.liveRows.size)
        assertEquals(1, h.mediaDao.idsIn("external_primary").size)
    }

    @Test
    fun `a retryable restore failure retries and after MAX_ATTEMPTS the item stays RESTORING`() =
        runTest {
            val vaultId = givenRestoring(1).single()
            h.writer.failInsert = true

            repeat(VaultMoveWorker.MAX_ATTEMPTS - 1) { n ->
                assertEquals("run ${n + 1}", Result.retry(), run())
                assertEquals(n + 1, h.dao.item(vaultId)!!.restoreAttempts)
                assertEquals(VaultItemState.RESTORING, h.dao.item(vaultId)!!.state)
            }
            assertEquals(Result.success(), run())

            val item = h.dao.item(vaultId)!!
            assertEquals(VaultItemState.RESTORING, item.state)
            assertEquals(VaultMoveWorker.MAX_ATTEMPTS, item.restoreAttempts)
            assertEquals(RestoreFailure.IO_ERROR.name, item.lastError)
            assertTrue(h.storage.itemFile(item.fileName).exists())
            // At the limit there is nothing left to run, and nothing retries it.
            assertEquals(false, h.dao.hasRunnableJobs())
            h.writer.failInsert = false
            assertEquals(Result.success(), run())
            assertNotNull(h.dao.item(vaultId))
        }

    @Test
    fun `a restore failure does not hot-loop inside one run`() = runTest {
        val vaultId = givenRestoring(1).single()
        h.externalSpace = 0

        assertEquals(Result.retry(), run())

        assertEquals(1, h.dao.item(vaultId)!!.restoreAttempts)
    }

    @Test
    fun `a permanent restore failure stays RESTORING without a retry and spares the others`() =
        runTest {
            val (bad, good) = givenRestoring(1, 2)
            tamper(bad)

            assertEquals(Result.success(), run())

            val item = h.dao.item(bad)!!
            assertEquals(VaultItemState.RESTORING, item.state)
            assertEquals(RestoreFailure.VAULT_FILE_CORRUPT.name, item.lastError)
            assertEquals(1, item.restoreAttempts)
            assertNull(h.dao.item(good))
        }

    @Test
    fun `cancelling the worker mid-restore keeps the item RESTORING and uncounted`() = runTest {
        val vaultId = givenRestoring(1).single()
        lateinit var running: Job
        h.writer.onWrite = { running.cancel() }

        running = async(Dispatchers.Default, CoroutineStart.LAZY) { run() }
        running.start()
        running.join()

        val item = h.dao.item(vaultId)!!
        assertEquals(VaultItemState.RESTORING, item.state)
        assertEquals(0, item.restoreAttempts)
        assertTrue(h.writer.liveRows.isEmpty())

        h.writer.onWrite = null
        assertEquals(Result.success(), run())
        assertNull(h.dao.item(vaultId))
        assertEquals(1, h.writer.liveRows.size)
    }

    @Test
    fun `the restore notification says Restoring private items with N of M`() = runTest {
        givenRestoring(1, 2, 3)
        val seen = mutableListOf<String>()
        var title: String? = null
        h.writer.onWrite = {
            notification()?.let {
                seen += it.text()
                title = it.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
            }
        }

        run()

        assertEquals(setOf("1 of 3", "2 of 3"), seen.toSet())
        assertEquals("Restoring private items", title)
        val last = checkNotNull(notification())
        assertEquals("3 of 3", last.text())
        assertEquals(
            "Restoring private items",
            last.extras.getCharSequence(Notification.EXTRA_TITLE).toString(),
        )
    }

    @Test
    fun `the move-in notification keeps its own title`() = runTest {
        given(1)

        run()

        assertEquals(
            "Securing private items",
            checkNotNull(notification()).extras.getCharSequence(Notification.EXTRA_TITLE)
                .toString(),
        )
    }

    @Test
    fun `getForegroundInfo says Restoring when only restores are pending`() = runTest {
        givenRestoring(1)

        val info = worker().getForegroundInfo()

        assertEquals(
            "Restoring private items",
            info.notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString(),
        )
    }

    // --- The loop hazard: a restored photo must not be re-hidden

    @Test
    fun `a restored photo without private tags is not re-tagged or re-enqueued`() = runTest {
        val tags = db.tagDao()
        h.givenOriginal(1, bytes)
        tags.assign(listOf(1), listOf(1)) // The built-in Private tag.
        val vaultId = h.enqueue(1).vaultId
        assertTrue(h.mover.moveIn(1) is MoveInResult.Committed)
        h.dao.completeOriginalRemoval(1)
        // The user removes the last private tag from the vault item, then restores it.
        tags.remove(listOf(vaultId), listOf(1))
        val repository =
            RoomVaultRepository(h.dao, h.storage, FakeVaultMoveScheduler(), h.originals)
        assertEquals(1, repository.enqueueMoveOut(listOf(vaultId)).handled)

        assertEquals(Result.success(), run())

        val newId = h.writer.liveRows.single().pending.id
        val noTags = { runBlocking { tags.tagsOf(newId, true, true).first() } }
        assertTrue(noTags().isEmpty())
        assertEquals(listOf(newId), h.mediaDao.visibleIds(listOf(newId), emptyList()))
        assertTrue(h.dao.jobs().isEmpty())
        assertTrue(h.mediaDao.carriedTags().isEmpty())
        // A later sync keeps it public and untagged.
        h.syncer.sync()
        assertTrue(noTags().isEmpty())
        assertEquals(listOf(newId), h.mediaDao.visibleIds(listOf(newId), emptyList()))
        assertTrue(h.dao.jobs().isEmpty())
    }

    // --- d. Notification and foreground

    @Test
    fun `creates the low-importance vault channel`() = runTest {
        given(1)

        run()

        val channel = context.getSystemService(NotificationManager::class.java)
            .getNotificationChannel("vault")
        assertNotNull(channel)
        assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
    }

    @Test
    fun `the notification shows N of M with a determinate bar`() = runTest {
        given(1, 2, 3)
        val seen = mutableListOf<String>()
        h.thumbnails.onMake = { notification()?.text()?.let(seen::add) }

        run()

        // The first item runs under setForeground's notification (the system posts that one).
        assertEquals(listOf("1 of 3", "2 of 3"), seen)
        val last = checkNotNull(notification())
        assertEquals("3 of 3", last.text())
        assertEquals(3, last.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
        assertEquals(3, last.extras.getInt(Notification.EXTRA_PROGRESS))
        assertEquals(false, last.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
        assertTrue(last.flags and Notification.FLAG_ONGOING_EVENT != 0)
    }

    @Test
    fun `getForegroundInfo describes the data sync notification`() = runTest {
        val info = worker().getForegroundInfo()

        assertEquals(VAULT_NOTIFICATION_ID, info.notificationId)
        assertEquals(
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            info.foregroundServiceType,
        )
        assertEquals("vault", info.notification.channelId)
    }

    @Test
    fun `a setForeground that fails does not fail the work`() = runTest {
        updater = ForegroundUpdater { _, _, _ ->
            CallbackToFutureAdapter.getFuture<Void> {
                it.setException(IllegalStateException("not allowed from the background"))
                "denied"
            }
        }
        given(1, 2)

        assertEquals(Result.success(), run())

        assertTrue(h.dao.jobs().isEmpty())
        assertNull(notification())
    }

    // --- g. Task 17: the reconcile at the end of a pass

    private val reconcileScheduler = FakeVaultMoveScheduler()

    private fun withRealReconcile() {
        reconciler = RoomVaultRepository(h.dao, h.storage, reconcileScheduler, h.originals)
    }

    @Test
    fun `a pass ends by queuing the restore of a vault item that has no private tag`() = runTest {
        withRealReconcile()
        val vaultId = h.givenSecured(1, bytes)

        assertEquals(Result.success(), run())

        assertEquals(VaultItemState.RESTORING, h.dao.item(vaultId)?.state)
        // A follow-up worker is asked for; the next pass restores it.
        assertEquals(1, reconcileScheduler.scheduleCalls)
        assertEquals(Result.success(), run())
        assertNull(h.dao.item(vaultId))
        assertEquals(1, h.writer.liveRows.size)
    }

    @Test
    fun `a move-in whose tag came off meanwhile ends with the original kept`() = runTest {
        withRealReconcile()
        givenBare(1)
        h.enqueue(1)

        assertEquals(Result.success(), run())

        // Committed without a private tag (the user removed it while the copy ran): cancelled,
        // nothing was written to the gallery and the original is still there.
        assertTrue(h.dao.itemsByState(VaultItemState.ENCRYPTED).isEmpty())
        assertTrue(h.writer.inserted.isEmpty())
        assertNotNull(h.mediaDao.get(1))
        assertTrue(h.noFiles())
    }

    @Test
    fun `with MANAGE_MEDIA an un-privated item never loses its original to the silent deletion`() =
        runTest {
            withRealReconcile()
            h.access.canManage = true
            givenBare(1)
            h.enqueue(1)

            assertEquals(Result.success(), run())

            // The tag came off while the copy ran: reconcile cancels the item BEFORE the silent
            // deletion, so the original is neither deleted nor restored under a new id.
            assertTrue(sent.isEmpty())
            assertNotNull(h.mediaDao.get(1))
            assertTrue(h.dao.itemsByState(VaultItemState.ENCRYPTED).isEmpty())
            assertTrue(h.writer.inserted.isEmpty())
            assertTrue(h.noFiles())
        }

    @Test
    fun `with MANAGE_MEDIA a private item still has its original deleted silently`() = runTest {
        withRealReconcile()
        h.access.canManage = true
        given(1)

        assertEquals(Result.success(), run())

        assertEquals(1, sent.size)
        assertEquals(1, h.dao.itemsByState(VaultItemState.SECURED).size)
    }

    @Test
    fun `a restore whose private tag came back is re-secured, not finished`() = runTest {
        val vaultId = givenRestoring(1).single()
        val ana = db.tagDao().insert(
            TagEntity(name = "Ana", isPrivate = true, isBuiltIn = false),
        )
        db.tagDao().assign(listOf(vaultId), listOf(ana))

        assertEquals(Result.success(), run())

        assertEquals(VaultItemState.SECURED, h.dao.item(vaultId)?.state)
        assertTrue(h.writer.liveRows.isEmpty())
        assertTrue(h.storage.itemFile(checkNotNull(h.dao.item(vaultId)).fileName).exists())
    }

    @Test
    fun `a failing reconcile does not fail the pass`() = runTest {
        reconciler = VaultReconciler { error("boom") }
        given(1)

        assertEquals(Result.success(), run())

        assertTrue(h.dao.jobs().isEmpty())
    }
}
