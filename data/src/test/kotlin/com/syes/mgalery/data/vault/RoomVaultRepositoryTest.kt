package com.syes.mgalery.data.vault

import androidx.room.withTransaction
import app.cash.turbine.test
import com.syes.mgalery.data.db.VaultItemState
import com.syes.mgalery.data.db.VaultJobState
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.sync.MediaSyncer
import com.syes.mgalery.data.testing.FakeMediaStoreSource
import com.syes.mgalery.data.testing.InMemorySyncStateStore
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaEntity
import com.syes.mgalery.data.testing.vaultItemEntity
import com.syes.mgalery.data.testing.vaultJob
import com.syes.mgalery.data.testing.vaultMediaEntity
import com.syes.mgalery.domain.model.VaultOverview
import com.syes.mgalery.domain.testing.FakeMediaAccessRepository
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RoomVaultRepositoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var db: VeilDatabase
    private lateinit var repository: RoomVaultRepository
    private val scheduler = FakeVaultMoveScheduler()

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        repository = RoomVaultRepository(
            db.vaultDao(),
            VaultStorage(File(tmp.root, "vault")),
            scheduler,
            VaultOriginals(
                db.vaultDao(),
                db.mediaDao(),
                MediaSyncer(
                    FakeMediaStoreSource(),
                    db.mediaDao(),
                    InMemorySyncStateStore(),
                    FakeMediaAccessRepository(),
                    db.trashDao(),
                ),
                RecordingConsentFactory(),
            ),
        )
    }

    @After
    fun tearDown() = db.close()

    private suspend fun givenOriginals(vararg ids: Long) =
        db.mediaDao().upsert(ids.map { mediaEntity(it) })

    private suspend fun names() = db.vaultDao().jobs().flatMap { listOf(it.fileName, it.thumbName) }

    @Test
    fun `enqueue returns how many jobs were created`() = runTest {
        givenOriginals(1, 2, 3)

        assertEquals(3, repository.enqueueMoveIn(listOf(1, 2, 3)))

        val jobs = db.vaultDao().jobs()
        assertEquals(setOf(1L, 2L, 3L), jobs.map { it.originalMediaId }.toSet())
        assertTrue(jobs.all { it.state == VaultJobState.QUEUED })
    }

    @Test
    fun `enqueue of nothing creates nothing`() = runTest {
        assertEquals(0, repository.enqueueMoveIn(emptyList()))
        assertTrue(db.vaultDao().jobs().isEmpty())
        assertEquals(0, scheduler.scheduleCalls)
    }

    @Test
    fun `schedules the worker once per call that created jobs`() = runTest {
        givenOriginals(1, 2)

        repository.enqueueMoveIn(listOf(1, 2))
        assertEquals(1, scheduler.scheduleCalls)

        // Nothing new: no worker needed.
        repository.enqueueMoveIn(listOf(1, 2))
        assertEquals(1, scheduler.scheduleCalls)
    }

    @Test
    fun `names are 32 lowercase hex and unique across seeds and calls`() = runTest {
        givenOriginals(1, 2, 3, 4)
        repository.enqueueMoveIn(listOf(1, 2))
        repository.enqueueMoveIn(listOf(3, 4))

        val all = names()
        assertEquals(8, all.size)
        assertEquals(8, all.toSet().size)
        val hex = Regex("[0-9a-f]{32}")
        assertTrue(all.all { hex.matches(it) })
    }

    @Test
    fun `re-enqueue of the same originals returns 0`() = runTest {
        givenOriginals(1, 2)
        assertEquals(2, repository.enqueueMoveIn(listOf(1, 2)))
        val before = db.vaultDao().jobs()

        assertEquals(0, repository.enqueueMoveIn(listOf(1, 2)))

        assertEquals(before, db.vaultDao().jobs())
    }

    @Test
    fun `only the new originals of a mixed call are counted`() = runTest {
        givenOriginals(1, 2)
        repository.enqueueMoveIn(listOf(1))

        assertEquals(1, repository.enqueueMoveIn(listOf(1, 2)))
        assertEquals(2, db.vaultDao().jobs().size)
    }

    @Test
    fun `originals that already have a vault item are skipped`() = runTest {
        givenOriginals(1, 2)
        db.mediaDao().upsert(listOf(vaultMediaEntity(-1)))
        db.vaultDao().insertItem(vaultItemEntity(-1, VaultItemState.ENCRYPTED, originalMediaId = 1))

        assertEquals(1, repository.enqueueMoveIn(listOf(1, 2)))

        assertEquals(listOf(2L), db.vaultDao().jobs().map { it.originalMediaId })
    }

    @Test
    fun `overview of an empty vault is EMPTY`() = runTest {
        repository.observeOverview().test {
            assertEquals(VaultOverview.EMPTY, awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `overview reflects jobs and items in every state`() = runTest {
        val dao = db.vaultDao()
        dao.insertJob(vaultJob(10, -1, VaultJobState.QUEUED))
        dao.insertJob(vaultJob(11, -2, VaultJobState.QUEUED))
        dao.insertJob(vaultJob(12, -3, VaultJobState.RUNNING))
        dao.insertJob(vaultJob(13, -4, VaultJobState.FAILED))
        db.mediaDao().upsert((-10L..-5L).map { vaultMediaEntity(it) })
        dao.insertItem(vaultItemEntity(-5, VaultItemState.ENCRYPTED, originalMediaId = 50))
        dao.insertItem(vaultItemEntity(-6, VaultItemState.ENCRYPTED, originalMediaId = 51))
        dao.insertItem(vaultItemEntity(-7, VaultItemState.ENCRYPTED, originalMediaId = 52))
        dao.insertItem(vaultItemEntity(-8, VaultItemState.RESTORING))
        dao.insertItem(vaultItemEntity(-9, VaultItemState.SECURED))
        dao.insertItem(vaultItemEntity(-10, VaultItemState.SECURED))

        repository.observeOverview().test {
            assertEquals(
                VaultOverview(
                    queued = 2,
                    running = 1,
                    failed = 1,
                    awaitingOriginalDelete = 3,
                    restoring = 1,
                    secured = 2,
                ),
                awaitItem(),
            )
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `overview updates live and never repeats a value`() = runTest {
        givenOriginals(1, 2)
        repository.observeOverview().test {
            assertEquals(VaultOverview.EMPTY, awaitItem())

            repository.enqueueMoveIn(listOf(1, 2))
            assertEquals(VaultOverview.EMPTY.copy(queued = 2), awaitItem())

            // Never a mixed 0/0 or 1/1 in between: one query, one consistent row.
            db.vaultDao().updateJobState(1, VaultJobState.RUNNING, now = 5)
            assertEquals(VaultOverview.EMPTY.copy(queued = 1, running = 1), awaitItem())

            db.vaultDao().updateJobState(2, VaultJobState.FAILED, now = 7)
            assertEquals(VaultOverview.EMPTY.copy(running = 1, failed = 1), awaitItem())

            // A write that changes no count emits nothing.
            db.vaultDao().updateJobState(1, VaultJobState.RUNNING, lastError = "x", now = 8)
            expectNoEvents()

            // The commit: the job goes and the item arrives in ONE transaction.
            db.withTransaction {
                db.mediaDao().upsert(listOf(vaultMediaEntity(-5)))
                db.vaultDao().deleteJob(1)
                db.vaultDao().insertItem(
                    vaultItemEntity(-5, VaultItemState.ENCRYPTED, originalMediaId = 1),
                )
            }
            assertEquals(
                VaultOverview.EMPTY.copy(failed = 1, awaitingOriginalDelete = 1),
                awaitItem(),
            )

            db.vaultDao().clearOriginal(-5)
            assertEquals(VaultOverview.EMPTY.copy(failed = 1, secured = 1), awaitItem())
            expectNoEvents()
            cancelAndIgnoreRemainingEvents()
        }
    }
}
