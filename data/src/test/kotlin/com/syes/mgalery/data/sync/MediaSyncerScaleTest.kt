package com.syes.mgalery.data.sync

import com.syes.mgalery.data.db.FavoriteEntity
import com.syes.mgalery.data.db.MEDIA_TYPE_VIDEO
import com.syes.mgalery.data.db.MediaDao
import com.syes.mgalery.data.db.TagEntity
import com.syes.mgalery.data.db.TrashDao
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.testing.FakeMediaStoreSource
import com.syes.mgalery.data.testing.InMemorySyncStateStore
import com.syes.mgalery.data.testing.PRIMARY
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaRow
import com.syes.mgalery.data.testing.videoRow
import com.syes.mgalery.domain.testing.FakeMediaAccessRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A large mixed index (30,000 pictures and videos over two volumes, some trashed) through the
 * whole sync pipeline: full scan, incremental scan, and the one-time index-version rescan.
 */
@RunWith(RobolectricTestRunner::class)
class MediaSyncerScaleTest {

    private lateinit var db: VeilDatabase
    private lateinit var dao: MediaDao
    private lateinit var trashDao: TrashDao
    private val source = FakeMediaStoreSource()
    private val stateStore = InMemorySyncStateStore()
    private lateinit var syncer: MediaSyncer

    private val ids = (1L..PRIMARY_COUNT).toList() + (1L..CARD_COUNT).map { CARD_BASE + it }
    private val expectedVideos = ids.count { it % 3 == 0L }
    private val expectedTrashed = ids.count { it % 50 == 0L }

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        dao = db.mediaDao()
        trashDao = db.trashDao()
        source.mounted[CARD] = "s1"
        source.batchSize = BATCH
        syncer = MediaSyncer(source, dao, stateStore, FakeMediaAccessRepository(), trashDao)
        // Primary: every 3rd is a video, every 50th trashed. Card: the same pattern, other IDs.
        source.add(*(1L..PRIMARY_COUNT).map { row(it, PRIMARY) }.toTypedArray())
        source.add(*(1L..CARD_COUNT).map { row(CARD_BASE + it, CARD) }.toTypedArray())
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `full, incremental and one-time rescans stay correct and batched`() = runTest {
        // Full scan.
        syncer.sync()

        assertEquals(TOTAL, countRows())
        assertEquals(expectedVideos, countVideos())
        assertEquals(expectedTrashed, countTrashed())
        assertEquals(listOf(PRIMARY to null, CARD to null), source.scans)
        // One query per volume, delivered in 500-row batches; nothing re-read by ID.
        assertTrue(source.scanBatches <= TOTAL / BATCH + 2)
        assertTrue(source.scannedIds.isEmpty())

        val samples = listOf(1L, 3L, 777L, PRIMARY_COUNT, CARD_BASE + 5, CARD_BASE + CARD_COUNT)
        val tagIds = samples.map { tagAndFavorite(it) }
        assertSamplesIntact(samples, tagIds)

        // Incremental: a few changed, deleted and new rows.
        val batchesBefore = source.scanBatches
        source.scans.clear()
        val changed = listOf(10L, 11L, 12L, CARD_BASE + 10)
        changed.forEach {
            val volume = if (it > CARD_BASE) CARD else PRIMARY
            source.add(row(it, volume).copy(generation = 1_000_000 + it, name = "renamed_$it"))
        }
        val deleted = listOf(20L, 21L, CARD_BASE + 20)
        deleted.forEach(source::remove)
        val added = listOf(PRIMARY_COUNT + 1, CARD_BASE + CARD_COUNT + 1)
        source.add(
            videoRow(added[0], generation = 2_000_000),
            videoRow(added[1], generation = 2_000_001, volumeName = CARD),
        )

        syncer.sync()

        assertEquals(TOTAL - deleted.size + added.size, countRows())
        assertEquals(2, source.scans.size)
        assertTrue(source.scans.all { it.second != null })
        // Only the handful of changed rows is read again.
        assertTrue(source.scanBatches - batchesBefore <= 2)
        assertEquals("renamed_10", dao.get(10)?.name)
        deleted.forEach { assertNull(dao.get(it)) }
        added.forEach { assertEquals(MEDIA_TYPE_VIDEO, dao.get(it)?.mediaType) }
        assertSamplesIntact(samples, tagIds)

        // One-time rescan after an index schema change: every volume is read in full again.
        stateStore.state = stateStore.state.copy(indexVersion = LEGACY_INDEX_VERSION)
        val rowsBefore = countRows()
        val videosBefore = countVideos()
        source.scans.clear()
        val rescanBatchesBefore = source.scanBatches

        syncer.sync()

        assertEquals(listOf(PRIMARY to null, CARD to null), source.scans)
        assertTrue(source.scanBatches - rescanBatchesBefore <= rowsBefore / BATCH + 2)
        assertEquals(rowsBefore, countRows())
        assertEquals(videosBefore, countVideos())
        assertEquals(INDEX_VERSION, stateStore.state.indexVersion)
        assertSamplesIntact(samples, tagIds)
    }

    private fun row(id: Long, volume: String): MediaRow {
        val trashed = id % 50 == 0L
        return if (id % 3 == 0L) {
            videoRow(id, volumeName = volume, isTrashed = trashed)
        } else {
            mediaRow(id, volumeName = volume, isTrashed = trashed)
        }
    }

    private suspend fun tagAndFavorite(mediaId: Long): Long {
        dao.addFavorite(FavoriteEntity(mediaId = mediaId, addedAt = 0))
        val tagId = db.tagDao().insert(TagEntity(name = "tag$mediaId", isPrivate = false))
        db.tagDao().assign(listOf(mediaId), listOf(tagId))
        return tagId
    }

    private suspend fun assertSamplesIntact(samples: List<Long>, tagIds: List<Long>) {
        samples.zip(tagIds).forEach { (id, tagId) ->
            assertNotNull("row $id", dao.get(id))
            assertTrue("favorite $id", dao.isFavorite(id))
            val tags = db.tagDao().tagsOf(id, includeRegular = true, includePrivate = true).first()
            assertEquals("tags of $id", setOf(tagId), tags.map { it.id }.toSet())
        }
        assertFalse(dao.isFavorite(2))
    }

    private fun count(sql: String): Int = db.openHelper.readableDatabase.query(sql).use {
        it.moveToFirst()
        it.getInt(0)
    }

    private fun countRows() = count("SELECT COUNT(*) FROM media")

    private fun countVideos() =
        count("SELECT COUNT(*) FROM media WHERE mediaType = $MEDIA_TYPE_VIDEO")

    private fun countTrashed() = count("SELECT COUNT(*) FROM media WHERE isTrashed = 1")

    private companion object {
        const val CARD = "1234-5678"
        const val PRIMARY_COUNT = 20_000L
        const val CARD_COUNT = 10_000L
        const val TOTAL = 30_000
        const val CARD_BASE = 100_000L
        const val BATCH = 500
    }
}
