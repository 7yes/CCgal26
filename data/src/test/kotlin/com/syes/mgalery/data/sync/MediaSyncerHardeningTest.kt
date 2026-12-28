package com.syes.mgalery.data.sync

import com.syes.mgalery.data.db.FavoriteEntity
import com.syes.mgalery.data.db.MediaDao
import com.syes.mgalery.data.db.TagEntity
import com.syes.mgalery.data.db.TrashDao
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.testing.FakeMediaStoreSource
import com.syes.mgalery.data.testing.InMemorySyncStateStore
import com.syes.mgalery.data.testing.PRIMARY
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaRow
import com.syes.mgalery.domain.model.MediaAccess
import com.syes.mgalery.domain.testing.FakeMediaAccessRepository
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

/** Sync hardening: confirm before dropping, keep a good cursor on failure, one full scan. */
@RunWith(RobolectricTestRunner::class)
class MediaSyncerHardeningTest {

    private lateinit var db: VeilDatabase
    private lateinit var dao: MediaDao
    private lateinit var trashDao: TrashDao
    private val source = FakeMediaStoreSource()
    private val stateStore = InMemorySyncStateStore()
    private val access = FakeMediaAccessRepository()
    private lateinit var syncer: MediaSyncer

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        dao = db.mediaDao()
        trashDao = db.trashDao()
        syncer = MediaSyncer(source, dao, stateStore, access, trashDao)
    }

    @After
    fun tearDown() = db.close()

    // Item 1: confirm before dropping.

    @Test
    fun `a partial ID set drops nothing and creates no carried tags`() = runTest {
        source.add(mediaRow(1), mediaRow(2), mediaRow(3))
        syncer.sync()
        dao.addFavorite(FavoriteEntity(mediaId = 2, addedAt = 0))
        val tagId = db.tagDao().insert(TagEntity(name = "Ana", isPrivate = true))
        db.tagDao().assign(listOf(2), listOf(tagId))
        source.hiddenFromIds = setOf(2L)

        syncer.sync()

        assertNotNull(dao.get(2))
        assertTrue(dao.isFavorite(2))
        assertEquals(emptyList<Any>(), dao.carriedTags())
        assertEquals(listOf(listOf(2L)), source.scannedIds.map { it.toList() })
    }

    @Test
    fun `deleted rows are still dropped while a partial ID set keeps the live ones`() = runTest {
        source.add(mediaRow(1), mediaRow(2), mediaRow(3))
        syncer.sync()
        source.remove(3)
        source.hiddenFromIds = setOf(2L)

        syncer.sync()

        assertNotNull(dao.get(1))
        assertNotNull(dao.get(2))
        assertNull(dao.get(3))
    }

    @Test
    fun `nothing missing makes no confirmation query`() = runTest {
        source.add(mediaRow(1), mediaRow(2))
        syncer.sync()
        source.scannedIds.clear()

        syncer.sync()

        assertTrue(source.scannedIds.isEmpty())
    }

    @Test
    fun `refresh confirms a gone row by ID before dropping it`() = runTest {
        source.add(mediaRow(1), mediaRow(2))
        syncer.sync()
        source.scannedIds.clear()
        source.remove(1)

        assertTrue(syncer.refresh(listOf(1, 2)))

        assertNull(dao.get(1))
        assertNotNull(dao.get(2))
        assertEquals(listOf(listOf(1L, 2L)), source.scannedIds.map { it.toList() })
    }

    // Item 2: keep the old cursor after a transient failure.

    @Test
    fun `a failure with a valid old cursor keeps it, and the trash log survives`() = runTest {
        source.add(mediaRow(1, isTrashed = true), mediaRow(2, generation = 7))
        syncer.sync()
        val old = stateStore.state.cursors.getValue(PRIMARY)
        trashDao.log(listOf(1), now = 0)
        source.failingVolumes = setOf(PRIMARY)

        syncer.sync()

        assertEquals(old, stateStore.state.cursors[PRIMARY])
        assertEquals(listOf(1L), trashDao.loggedIds())
        source.failingVolumes = emptySet()
        source.add(mediaRow(3, generation = 20))

        syncer.sync()

        assertEquals(PRIMARY to old.generation, source.scans.last())
        assertNotNull(dao.get(3))
        assertEquals(listOf(1L), trashDao.loggedIds())
    }

    @Test
    fun `a failure keeps the old cursor's unverified flag`() = runTest {
        source.add(mediaRow(1))
        syncer.sync()
        val old = VolumeCursor("v1", 1, verified = false)
        stateStore.state = stateStore.state.copy(cursors = mapOf(PRIMARY to old))
        source.failingVolumes = setOf(PRIMARY)

        syncer.sync()

        assertEquals(old, stateStore.state.cursors[PRIMARY])
    }

    @Test
    fun `a failure after a version change leaves no cursor`() = runTest {
        source.add(mediaRow(1))
        syncer.sync()
        source.mounted[PRIMARY] = "v2"
        source.failingVolumes = setOf(PRIMARY)

        syncer.sync()

        assertNull(stateStore.state.cursors[PRIMARY])
    }

    @Test
    fun `a failure under partial access leaves no cursor`() = runTest {
        source.add(mediaRow(1))
        syncer.sync()
        access.current = MediaAccess.PARTIAL
        source.failingVolumes = setOf(PRIMARY)

        syncer.sync()

        assertNull(stateStore.state.cursors[PRIMARY])
    }

    @Test
    fun `a failure back on full access after partial leaves no cursor`() = runTest {
        source.add(mediaRow(1))
        access.current = MediaAccess.PARTIAL
        syncer.sync()
        access.current = MediaAccess.FULL
        source.failingVolumes = setOf(PRIMARY)

        syncer.sync()

        assertNull(stateStore.state.cursors[PRIMARY])
    }

    @Test
    fun `a failure with a legacy index version leaves no cursor`() = runTest {
        source.add(mediaRow(1))
        syncer.sync()
        stateStore.state = stateStore.state.copy(indexVersion = LEGACY_INDEX_VERSION)
        source.failingVolumes = setOf(PRIMARY)

        syncer.sync()

        assertNull(stateStore.state.cursors[PRIMARY])
    }

    @Test
    fun `a failure without a previous cursor leaves no cursor`() = runTest {
        source.add(mediaRow(1))
        source.failingVolumes = setOf(PRIMARY)

        syncer.sync()

        assertNull(stateStore.state.cursors[PRIMARY])
    }

    // Item 3: two volumes, one fails.

    @Test
    fun `a failing volume leaves the other one syncing and is repaired next time`() = runTest {
        twoVolumes()
        source.remove(1)
        source.remove(CARD_ROW)
        source.add(mediaRow(CARD_NEW, volumeName = CARD, generation = 50))
        source.failingVolumes = setOf(PRIMARY)

        syncer.sync()

        // B moved on.
        assertNull(dao.get(CARD_ROW))
        assertNotNull(dao.get(CARD_NEW))
        assertEquals(50L, stateStore.state.cursors.getValue(CARD).generation)
        // A kept its rows (visible, not dropped) and its old cursor.
        assertEquals(true, dao.get(1)?.isAvailable)
        assertEquals(oldPrimary, stateStore.state.cursors[PRIMARY])

        source.failingVolumes = emptySet()
        syncer.sync()

        assertNull(dao.get(1))
        assertNotNull(dao.get(2))
        assertEquals(PRIMARY to oldPrimary.generation, source.scans.last { it.first == PRIMARY })
    }

    @Test
    fun `a failing volume never touches the rows of the other one, and the reverse`() = runTest {
        twoVolumes()
        source.remove(1)
        source.remove(CARD_ROW)
        source.failingVolumes = setOf(CARD)

        syncer.sync()

        assertNull(dao.get(1))
        assertEquals(true, dao.get(CARD_ROW)?.isAvailable)
        assertNotNull(dao.get(CARD_ROW + 1))

        source.failingVolumes = setOf(PRIMARY)
        source.add(mediaRow(5, generation = 60))
        syncer.sync()

        assertNull(dao.get(CARD_ROW))
        assertNull(dao.get(5))
        assertNotNull(dao.get(2))
    }

    // Item 4: one full scan after a reset.

    @Test
    fun `a full sync of a large library scans once per volume and re-reads nothing by ID`() =
        runTest {
            bigLibrary()

            syncer.sync()

            assertEquals(listOf(PRIMARY to null, CARD to null), source.scans)
            assertTrue(source.scannedIds.isEmpty())
            assertEquals(5_000, count())
        }

    @Test
    fun `a reset full sync makes one ID query per volume with skipped rows`() = runTest {
        bigLibrary()
        syncer.sync()
        source.scans.clear()
        source.mounted[PRIMARY] = "v2"
        source.mounted[CARD] = "s2"
        source.skippedInScan = setOf(1L, 2L, 3L, CARD_BASE + 1)

        syncer.sync()

        assertEquals(listOf(PRIMARY to null, CARD to null), source.scans)
        assertEquals(2, source.scannedIds.size)
        assertEquals(5_000, count())
    }

    private var oldPrimary = VolumeCursor("v1", 0)

    private suspend fun twoVolumes() {
        source.mounted[CARD] = "s1"
        source.add(
            mediaRow(1, generation = 1),
            mediaRow(2, generation = 2),
            mediaRow(CARD_ROW, volumeName = CARD, generation = 3),
            mediaRow(CARD_ROW + 1, volumeName = CARD, generation = 4),
        )
        syncer.sync()
        oldPrimary = stateStore.state.cursors.getValue(PRIMARY)
        assertFalse(dao.isFavorite(1))
    }

    private fun bigLibrary() {
        source.mounted[CARD] = "s1"
        source.batchSize = 500
        source.add(*(1L..2_500L).map { mediaRow(it) }.toTypedArray())
        source.add(*(1L..2_500L).map { mediaRow(CARD_BASE + it, volumeName = CARD) }.toTypedArray())
    }

    private fun count(): Int = db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM media")
        .use {
            it.moveToFirst()
            it.getInt(0)
        }

    private companion object {
        const val CARD = "1234-5678"
        const val CARD_BASE = 100_000L
        const val CARD_ROW = CARD_BASE + 10
        const val CARD_NEW = CARD_BASE + 99
    }
}
