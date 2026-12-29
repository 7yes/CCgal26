package com.syes.mgalery.data.db

import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaEntity
import com.syes.mgalery.data.testing.vaultMediaEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class VaultCommitMoveInTest {
    private lateinit var db: VeilDatabase
    private lateinit var dao: VaultDao

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        dao = db.vaultDao()
    }

    @After
    fun tearDown() = db.close()

    private suspend fun givenJob(): VaultJobEntity {
        db.mediaDao().upsert(listOf(mediaEntity(1)))
        return dao.enqueueMoveIn(listOf(VaultJobSeed(1, "f".repeat(32), "t".repeat(32)))).single()
    }

    private fun rows(job: VaultJobEntity): Pair<MediaEntity, VaultItemEntity> {
        val original = mediaEntity(1)
        val row = vaultMediaEntity(job.vaultId).copy(fingerprint = original.fingerprint)
        val item = VaultItemEntity(
            mediaId = job.vaultId,
            state = VaultItemState.ENCRYPTED,
            originalMediaId = 1,
            originalUri = original.uri,
            originalVolume = original.volumeName,
            originalFingerprint = original.fingerprint,
            fileName = job.fileName,
            thumbName = null,
            metaBlob = byteArrayOf(1),
            createdAt = 9,
        )
        return row to item
    }

    private suspend fun vaultRows() = db.mediaDao().countExisting((-100L..-1L).toList())

    @Test
    fun `committing the same job twice creates one vault row`() = runTest {
        val job = givenJob()
        val (row, item) = rows(job)

        assertEquals(MoveInCommit.COMMITTED, dao.commitMoveIn(row, item))
        assertEquals(MoveInCommit.ALREADY_COMMITTED, dao.commitMoveIn(row, item))

        assertEquals(1, vaultRows())
        assertEquals(1, dao.itemsByState(VaultItemState.ENCRYPTED).size)
        assertTrue(dao.jobs().isEmpty())
    }

    @Test
    fun `concurrent commits of one job create one vault row`() {
        lateinit var job: VaultJobEntity
        runBlocking { job = givenJob() }
        val (row, item) = rows(job)

        val outcomes = runBlocking {
            (1..8).map { async(Dispatchers.Default) { dao.commitMoveIn(row, item) } }.awaitAll()
        }

        assertEquals(1, outcomes.count { it == MoveInCommit.COMMITTED })
        assertEquals(7, outcomes.count { it == MoveInCommit.ALREADY_COMMITTED })
        assertEquals(1, runBlocking { vaultRows() })
    }

    @Test
    fun `a commit without its job changes nothing`() = runTest {
        val job = givenJob()
        val (row, item) = rows(job)
        dao.deleteJob(1)

        assertEquals(MoveInCommit.JOB_MISSING, dao.commitMoveIn(row, item))

        assertEquals(0, vaultRows())
        assertNull(dao.item(job.vaultId))
    }

    @Test
    fun `a job journaled under another vault id is not committed`() = runTest {
        val job = givenJob()
        val (row, item) = rows(job)

        assertEquals(
            MoveInCommit.JOB_MISSING,
            dao.commitMoveIn(row.copy(id = -90), item.copyWithId(-90)),
        )
        assertEquals(0, vaultRows())
    }

    @Test
    fun `an original that is gone or changed rolls nothing in`() = runTest {
        val job = givenJob()
        val (row, item) = rows(job)
        db.mediaDao().upsert(listOf(mediaEntity(1, size = 5)))

        assertEquals(MoveInCommit.ORIGINAL_GONE, dao.commitMoveIn(row, item))

        assertEquals(0, vaultRows())
        assertNull(dao.item(job.vaultId))
        assertEquals(job.vaultId, dao.job(1)?.vaultId)

        db.mediaDao().delete(listOf(1))
        assertEquals(MoveInCommit.ORIGINAL_GONE, dao.commitMoveIn(row, item))
        assertEquals(0, vaultRows())
    }

    private fun VaultItemEntity.copyWithId(id: Long) = VaultItemEntity(
        mediaId = id,
        state = state,
        originalMediaId = originalMediaId,
        originalUri = originalUri,
        originalVolume = originalVolume,
        originalFingerprint = originalFingerprint,
        fileName = fileName,
        thumbName = thumbName,
        metaBlob = metaBlob,
        createdAt = createdAt,
    )
}
