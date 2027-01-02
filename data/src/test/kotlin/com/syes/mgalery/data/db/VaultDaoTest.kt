package com.syes.mgalery.data.db

import android.database.sqlite.SQLiteConstraintException
import com.syes.mgalery.data.testing.PRIMARY
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaEntity
import com.syes.mgalery.data.testing.vaultItemEntity
import com.syes.mgalery.data.testing.vaultJob
import com.syes.mgalery.data.testing.vaultMediaEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class VaultDaoTest {

    private lateinit var db: VeilDatabase
    private lateinit var dao: VaultDao

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        dao = db.vaultDao()
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `forgetCarriedTags removes one fingerprint on every volume and nothing else`() = runTest {
        val media = db.mediaDao()
        val tags = db.tagDao()
        val secret = tags.insert(TagEntity(name = "Secret", isPrivate = true))
        val trip = tags.insert(TagEntity(name = "Trip", isPrivate = false))
        media.upsert(
            listOf(
                mediaEntity(1),
                mediaEntity(2, volumeName = "1234-5678"),
                mediaEntity(3, size = 2_000),
            ),
        )
        tags.assign(listOf(1, 2, 3), listOf(secret, trip))
        media.carryTags(listOf(1, 2, 3))
        assertEquals(6, media.carriedTags().size)
        val other = mediaEntity(3, size = 2_000).fingerprint

        dao.forgetCarriedTags(mediaEntity(1).fingerprint)

        assertEquals(
            setOf(CarriedTagEntity(PRIMARY, other, secret), CarriedTagEntity(PRIMARY, other, trip)),
            media.carriedTags().toSet(),
        )
        assertEquals(2, media.carriedTags().size)
        // Tag assignments and the media rows stay.
        assertEquals(setOf(secret, trip), tagIds(1))
        assertNotNull(media.get(2))
    }

    @Test
    fun `forgetCarriedTags with nothing carried changes nothing`() = runTest {
        dao.forgetCarriedTags(mediaEntity(1).fingerprint)

        assertEquals(emptyList<CarriedTagEntity>(), db.mediaDao().carriedTags())
    }

    @Test
    fun `vault rows are neither donors nor recipients of the carry queries`() = runTest {
        val media = db.mediaDao()
        val tags = db.tagDao()
        val secret = tags.insert(TagEntity(name = "Secret", isPrivate = true))
        val trip = tags.insert(TagEntity(name = "Trip", isPrivate = false))
        media.upsert(listOf(mediaEntity(1), vaultMediaEntity(-1), mediaEntity(2)))
        media.setAvailable(listOf(-1), available = false)
        tags.assign(listOf(-1), listOf(secret, trip))

        // Donor: the vault row's tags go nowhere.
        media.carryTags(listOf(-1))
        media.carryPrivateTags(listOf(-1))
        assertEquals(emptyList<CarriedTagEntity>(), media.carriedTags())
        media.inheritTwinTags(listOf(1, 2))
        media.inheritPrivateTagsOfUnavailableTwins(listOf(1, 2))
        media.sharePrivateTagsWithTwins(listOf(-1))
        assertEquals(emptySet<Long>(), tagIds(1) + tagIds(2))
        assertEquals(emptyList<Long>(), media.volumesOf(listOf(-1)).map { it.id })
        assertEquals(emptyList<Long>(), media.idsIn(VAULT_VOLUME))
        assertEquals(emptyList<Long>(), media.unavailableIdsIn(VAULT_VOLUME))

        // Recipient: tags of look-alikes don't reach the vault row.
        tags.remove(listOf(-1), listOf(secret, trip))
        tags.assign(listOf(1), listOf(secret, trip))
        media.carryTags(listOf(1))
        media.sharePrivateTagsWithTwins(listOf(1))
        media.inheritCarriedPrivateTags(listOf(-1))
        media.inheritCarriedRegularTags(listOf(-1))
        media.inheritTwinTags(listOf(-1))
        assertEquals(emptySet<Long>(), tagIds(-1))
    }

    private suspend fun tagIds(mediaId: Long): Set<Long> =
        db.tagDao().tagsOf(mediaId, includeRegular = true, includePrivate = true).first()
            .mapTo(HashSet()) { it.id }

    private fun seed(id: Long) =
        VaultJobSeed(id, fileName = "f$id".padEnd(32, '0'), thumbName = "t$id".padEnd(32, '0'))

    @Test
    fun `empty enqueue returns nothing`() = runTest {
        assertEquals(emptyList<VaultJobEntity>(), dao.enqueueMoveIn(emptyList()))
    }

    @Test
    fun `ids are negative and strictly decreasing across calls`() = runTest {
        val first = dao.enqueueMoveIn(listOf(seed(10), seed(11)))
        val second = dao.enqueueMoveIn(listOf(seed(12)))

        val ids = (first + second).map { it.vaultId }
        assertEquals(listOf(-1L, -2L, -3L), ids)
        assertTrue(ids.all { it < 0 })
        assertEquals(listOf(10L, 11L, 12L), (first + second).map { it.originalMediaId })
        assertEquals(VaultJobState.QUEUED, first[0].state)
        assertEquals("f10".padEnd(32, '0'), first[0].fileName)
        assertEquals(0, first[0].attempts)
    }

    @Test
    fun `ids skip existing vault rows even without a job`() = runTest {
        db.mediaDao().upsert(listOf(vaultMediaEntity(-5)))

        val jobs = dao.enqueueMoveIn(listOf(seed(10)))

        assertEquals(listOf(-6L), jobs.map { it.vaultId })
    }

    @Test
    fun `ids skip ids held by jobs`() = runTest {
        dao.insertJob(vaultJob(originalMediaId = 99, vaultId = -9))

        val jobs = dao.enqueueMoveIn(listOf(seed(10)))

        assertEquals(listOf(-10L), jobs.map { it.vaultId })
    }

    @Test
    fun `ids never collide with positive media ids`() = runTest {
        db.mediaDao().upsert(listOf(mediaEntity(500)))

        assertEquals(listOf(-1L), dao.enqueueMoveIn(listOf(seed(500))).map { it.vaultId })
    }

    @Test
    fun `ids are never reused after the lowest item and job are deleted`() = runTest {
        val first = dao.enqueueMoveIn(listOf(seed(10), seed(11))).map { it.vaultId }
        assertEquals(listOf(-1L, -2L), first)
        db.mediaDao().upsert(listOf(vaultMediaEntity(-2)))
        dao.insertItem(vaultItemEntity(-2))

        // The lowest job and item go away: their ids are still never handed out again.
        dao.deleteJob(10)
        dao.deleteJob(11)
        db.mediaDao().delete(listOf(-2))
        val next = dao.enqueueMoveIn(listOf(seed(12))).map { it.vaultId }

        assertEquals(listOf(-3L), next)
    }

    @Test
    fun `repeated calls keep going down`() = runTest {
        val ids = (1L..6L).flatMap { n ->
            val jobs = dao.enqueueMoveIn(listOf(seed(n * 10), seed(n * 10 + 1)))
            jobs.forEach { dao.deleteJob(it.originalMediaId) }
            jobs.map { it.vaultId }
        }

        assertEquals((1L..12L).map { -it }, ids)
    }

    @Test
    fun `a vault id is unique among jobs`() = runTest {
        dao.insertJob(vaultJob(originalMediaId = 10, vaultId = -4))

        val failed = runCatching { dao.insertJob(vaultJob(originalMediaId = 11, vaultId = -4)) }

        assertTrue(failed.exceptionOrNull() is SQLiteConstraintException)
    }

    @Test
    fun `enqueue is idempotent`() = runTest {
        val first = dao.enqueueMoveIn(listOf(seed(10), seed(10)))
        val again = dao.enqueueMoveIn(listOf(seed(10)))

        assertEquals(1, first.size)
        assertEquals(emptyList<VaultJobEntity>(), again)
        assertEquals(1, dao.jobs().size)
    }

    @Test
    fun `enqueue skips originals already moved into the vault`() = runTest {
        db.mediaDao().upsert(
            listOf(vaultMediaEntity(-1), vaultMediaEntity(-2), vaultMediaEntity(-3)),
        )
        dao.insertItem(vaultItemEntity(-1, VaultItemState.ENCRYPTED, originalMediaId = 10))
        dao.insertItem(vaultItemEntity(-2, VaultItemState.RESTORING, originalMediaId = 11))

        val jobs = dao.enqueueMoveIn(listOf(seed(10), seed(11), seed(12), seed(-3)))

        assertEquals(listOf(12L), jobs.map { it.originalMediaId })
        assertEquals(listOf(-4L), jobs.map { it.vaultId })
    }

    @Test
    fun `a secured item no longer blocks a new original with the reused id`() = runTest {
        db.mediaDao().upsert(listOf(vaultMediaEntity(-1)))
        dao.insertItem(vaultItemEntity(-1, VaultItemState.ENCRYPTED, originalMediaId = 10))
        dao.clearOriginal(-1)

        assertEquals(listOf(10L), dao.enqueueMoveIn(listOf(seed(10))).map { it.originalMediaId })
    }

    @Test
    fun `clearOriginal nulls the original fields and secures the item`() = runTest {
        db.mediaDao().upsert(listOf(vaultMediaEntity(-1)))
        dao.insertItem(vaultItemEntity(-1, VaultItemState.ENCRYPTED, originalMediaId = 10))

        dao.clearOriginal(-1)

        val item = dao.item(-1)!!
        assertEquals(VaultItemState.SECURED, item.state)
        assertNull(item.originalMediaId)
        assertNull(item.originalUri)
        assertNull(item.originalVolume)
        assertNull(item.originalFingerprint)
    }

    @Test
    fun `items by state, update state and counts`() = runTest {
        db.mediaDao().upsert(listOf(vaultMediaEntity(-1), vaultMediaEntity(-2)))
        dao.insertItem(vaultItemEntity(-1, VaultItemState.ENCRYPTED, originalMediaId = 10))
        dao.insertItem(vaultItemEntity(-2, VaultItemState.SECURED))

        assertEquals(listOf(-1L), dao.itemsByState(VaultItemState.ENCRYPTED).map { it.mediaId })
        assertEquals(1, dao.countByState(VaultItemState.SECURED).first())

        dao.updateItemState(-1, VaultItemState.RESTORING)

        assertEquals(VaultItemState.RESTORING, dao.item(-1)?.state)
        assertEquals(0, dao.countByState(VaultItemState.ENCRYPTED).first())
        dao.deleteItem(-2)
        assertNull(dao.item(-2))
    }

    @Test
    fun `jobs by state, update state and delete`() = runTest {
        dao.insertJob(vaultJob(10, -1, VaultJobState.QUEUED))
        dao.insertJob(vaultJob(11, -2, VaultJobState.RUNNING))
        dao.insertJob(vaultJob(12, -3, VaultJobState.FAILED))

        assertEquals(listOf(10L), dao.jobsByState(VaultJobState.QUEUED).map { it.originalMediaId })
        assertEquals(
            listOf(11L),
            dao.observeJobsByState(VaultJobState.RUNNING).first().map {
                it.originalMediaId
            },
        )
        assertEquals(1, dao.countJobsByState(VaultJobState.FAILED).first())

        dao.updateJobState(10, VaultJobState.FAILED, lastError = "boom", now = 7)

        val job = dao.job(10)!!
        assertEquals(VaultJobState.FAILED, job.state)
        assertEquals("boom", job.lastError)
        assertEquals(7L, job.updatedAt)

        dao.deleteJob(10)
        assertNull(dao.job(10))
    }

    @Test
    fun `attempts and tmp names are recorded on the job`() = runTest {
        dao.insertJob(vaultJob(10, -1))

        dao.startAttempt(10, tmpNames = "aa,bb", now = 9)

        val job = dao.job(10)!!
        assertEquals(1, job.attempts)
        assertEquals("aa,bb", job.tmpNames)
        assertEquals(VaultJobState.RUNNING, job.state)
        assertEquals(listOf(10L), dao.jobsWithTmp().map { it.originalMediaId })
    }

    @Test
    fun `known names include items and jobs`() = runTest {
        db.mediaDao().upsert(listOf(vaultMediaEntity(-1), vaultMediaEntity(-2)))
        dao.insertItem(vaultItemEntity(-1, fileName = "item1", thumbName = "thumb1"))
        dao.insertItem(vaultItemEntity(-2, fileName = "item2", thumbName = null))
        dao.insertJob(vaultJob(10, -3, fileName = "jobfile", thumbName = "jobthumb"))

        assertEquals(setOf("item1", "item2", "jobfile"), dao.fileNames())
        assertEquals(setOf("thumb1", "jobthumb"), dao.thumbNames())
    }

    @Test
    fun `known tmp names split the comma list`() = runTest {
        dao.insertJob(vaultJob(10, -1, tmpNames = "aa,bb"))
        dao.insertJob(vaultJob(11, -2, tmpNames = "cc"))
        dao.insertJob(vaultJob(12, -3, tmpNames = null))

        assertEquals(setOf("aa", "bb", "cc"), dao.knownTmpNames())
    }

    @Test
    fun `deleting the vault media row cascades to its item`() = runTest {
        db.mediaDao().upsert(listOf(vaultMediaEntity(-1)))
        dao.insertItem(vaultItemEntity(-1))

        db.mediaDao().delete(listOf(-1))

        assertNull(dao.item(-1))
    }

    @Test
    fun `an item needs its media row`() = runTest {
        val failed = runCatching { dao.insertItem(vaultItemEntity(-1)) }.exceptionOrNull()

        assertTrue(failed is SQLiteConstraintException)
    }

    @Test
    fun `tags and favorites of a vault row work and cascade`() = runTest {
        db.mediaDao().upsert(listOf(vaultMediaEntity(-1)))
        val beach = db.tagDao().insert(TagEntity(name = "Beach", isPrivate = false))
        db.tagDao().assign(listOf(-1), listOf(beach))
        db.mediaDao().addFavorites(listOf(-1), now = 1)

        assertEquals(
            listOf(beach),
            db.tagDao().tagsOf(-1, includeRegular = true, includePrivate = true).first().map {
                it.id
            },
        )
        assertTrue(db.mediaDao().isFavorite(-1))

        db.tagDao().remove(listOf(-1), listOf(beach))
        db.mediaDao().removeFavorites(listOf(-1))

        assertEquals(
            emptyList<Long>(),
            db.tagDao().tagsOf(-1, includeRegular = true, includePrivate = true).first().map {
                it.id
            },
        )
        assertTrue(!db.mediaDao().isFavorite(-1))
    }

    @Test
    fun `vault rows keep their fields and stay available after the volume check`() = runTest {
        db.mediaDao().upsert(listOf(vaultMediaEntity(-1), mediaEntity(1)))

        db.mediaDao().markOtherVolumesUnavailable(listOf("external_primary"))

        val row = db.mediaDao().get(-1)
        assertNotNull(row)
        assertTrue(row!!.isVault)
        assertTrue(row.isAvailable)
        assertEquals(VAULT_VOLUME, row.volumeName)
    }
}
