package com.syes.mgalery.data.sync

import com.syes.mgalery.data.db.FavoriteEntity
import com.syes.mgalery.data.db.MediaDao
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.testing.PRIMARY
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaRow
import com.syes.mgalery.domain.model.MediaAccess
import com.syes.mgalery.domain.testing.FakeMediaAccessRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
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

@RunWith(RobolectricTestRunner::class)
class MediaSyncerTest {

    private lateinit var db: VeilDatabase
    private lateinit var dao: MediaDao
    private val source = FakeMediaStoreSource()
    private val stateStore = InMemorySyncStateStore()
    private val access = FakeMediaAccessRepository()
    private lateinit var syncer: MediaSyncer

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        dao = db.mediaDao()
        syncer = MediaSyncer(source, dao, stateStore, access)
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `first sync mirrors every row, trashed included`() = runTest {
        source.add(mediaRow(1, generation = 5), mediaRow(2, generation = 7, isTrashed = true))

        syncer.sync()

        assertEquals(false, dao.get(1)?.isTrashed)
        assertEquals(true, dao.get(2)?.isTrashed)
        assertEquals(listOf(PRIMARY to null), source.scans)
        assertEquals(VolumeCursor("v1", 7), stateStore.state.cursors[PRIMARY])
    }

    @Test
    fun `incremental sync reads newer rows and drops deleted files with their favorites`() =
        runTest {
            source.add(mediaRow(1, generation = 5), mediaRow(2, generation = 6))
            syncer.sync()
            dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))
            source.remove(1)
            source.add(mediaRow(3, generation = 9))

            syncer.sync()

            assertEquals(PRIMARY to 6L, source.scans.last())
            assertNull(dao.get(1))
            assertFalse(dao.isFavorite(1))
            assertNotNull(dao.get(3))
            assertEquals(9L, stateStore.state.cursors.getValue(PRIMARY).generation)
        }

    @Test
    fun `a new MediaStore version forces a full scan`() = runTest {
        source.add(mediaRow(1))
        syncer.sync()
        source.mounted[PRIMARY] = "v2"

        syncer.sync()

        assertEquals(PRIMARY to null, source.scans.last())
    }

    @Test
    fun `partial access hides unselected rows but keeps them and their favorites`() = runTest {
        source.add(mediaRow(1), mediaRow(2))
        syncer.sync()
        dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))
        access.current = MediaAccess.PARTIAL
        source.selected = setOf(2L)

        syncer.sync()

        assertEquals(false, dao.get(1)?.isAvailable)
        assertTrue(dao.isFavorite(1))
        assertEquals(true, dao.get(2)?.isAvailable)
    }

    @Test
    fun `no access leaves the index untouched`() = runTest {
        source.add(mediaRow(1))
        syncer.sync()
        access.current = MediaAccess.NONE
        source.remove(1)

        syncer.sync()

        assertNotNull(dao.get(1))
        assertEquals(1, source.scans.size)
    }

    @Test
    fun `rows on an unmounted volume become unavailable`() = runTest {
        source.mounted["1234-5678"] = "s1"
        source.add(mediaRow(1), mediaRow(2, volumeName = "1234-5678"))
        syncer.sync()
        source.mounted.remove("1234-5678")

        syncer.sync()

        assertEquals(true, dao.get(1)?.isAvailable)
        assertEquals(false, dao.get(2)?.isAvailable)
    }

    @Test
    fun `regranting full access restores hidden rows with their favorites`() = runTest {
        source.add(mediaRow(1), mediaRow(2))
        syncer.sync()
        dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))
        access.current = MediaAccess.PARTIAL
        source.selected = setOf(2L)
        syncer.sync()
        access.current = MediaAccess.FULL
        source.selected = null

        syncer.sync()

        assertEquals(true, dao.get(1)?.isAvailable)
        assertTrue(dao.isFavorite(1))
    }

    @Test
    fun `a row skipped by the scan is still indexed`() = runTest {
        source.add(mediaRow(1), mediaRow(2))
        source.skippedInScan = setOf(2L)

        syncer.sync()

        assertNotNull(dao.get(2))
    }

    @Test
    fun `a row skipped by a full rescan is not deleted`() = runTest {
        source.add(mediaRow(1), mediaRow(2))
        syncer.sync()
        dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))
        source.mounted[PRIMARY] = "v2"
        source.skippedInScan = setOf(1L)

        syncer.sync()

        assertNotNull(dao.get(1))
        assertTrue(dao.isFavorite(1))
    }

    @Test
    fun `an emptied index is rebuilt even when cursors survive`() = runTest {
        source.add(mediaRow(1), mediaRow(2))
        syncer.sync()
        dao.delete(listOf(1, 2))

        syncer.sync()

        assertNotNull(dao.get(1))
        assertNotNull(dao.get(2))
    }

    @Test
    fun `a failing volume keeps its rows and is fully rescanned next time`() = runTest {
        source.add(mediaRow(1), mediaRow(2))
        syncer.sync()
        source.remove(1)
        source.failIds = true

        syncer.sync()

        assertNotNull(dao.get(1))
        assertNull(stateStore.state.cursors[PRIMARY])
        source.failIds = false

        syncer.sync()

        assertEquals(PRIMARY to null, source.scans.last())
        assertNull(dao.get(1))
    }

    @Test
    fun `no mounted volume leaves the index untouched`() = runTest {
        source.add(mediaRow(1))
        syncer.sync()
        source.mounted.clear()

        syncer.sync()

        assertEquals(true, dao.get(1)?.isAvailable)
    }

    private class FakeMediaStoreSource : MediaStoreSource {
        val mounted = mutableMapOf(PRIMARY to "v1")
        var selected: Set<Long>? = null
        var skippedInScan: Set<Long> = emptySet()
        var failIds = false
        val scans = mutableListOf<Pair<String, Long?>>()
        val scannedIds = mutableListOf<Collection<Long>>()
        private val rows = linkedMapOf<Long, MediaRow>()

        fun add(vararg added: MediaRow) = added.forEach { rows[it.id] = it }

        fun remove(id: Long) {
            rows.remove(id)
        }

        private fun visible(volume: String) =
            rows.values.filter { it.volumeName == volume && selected?.contains(it.id) != false }

        override fun volumes(): Map<String, String> = mounted.toMap()

        override suspend fun scan(
            volume: String,
            sinceGeneration: Long?,
            onBatch: suspend (List<MediaRow>) -> Unit,
        ) {
            scans += volume to sinceGeneration
            visible(volume)
                .filter { it.id !in skippedInScan }
                .filter { sinceGeneration == null || it.generation > sinceGeneration }
                .chunked(2)
                .forEach { onBatch(it) }
        }

        override fun generation(volume: String): Long =
            rows.values.filter { it.volumeName == volume }.maxOfOrNull { it.generation } ?: 0L

        override suspend fun scanIds(
            volume: String,
            ids: Collection<Long>,
            onBatch: suspend (List<MediaRow>) -> Unit,
        ) {
            scannedIds += ids
            val wanted = visible(volume).filter { it.id in ids }
            if (wanted.isNotEmpty()) onBatch(wanted)
        }

        override fun ids(volume: String): Set<Long> {
            check(!failIds) { "ids failed" }
            return visible(volume).map { it.id }.toSet()
        }

        override fun changes(): Flow<Unit> = emptyFlow()
    }

    private class InMemorySyncStateStore : SyncStateStore {
        var state = SyncState(access = null, cursors = emptyMap())
        override suspend fun read(): SyncState = state
        override suspend fun write(state: SyncState) {
            this.state = state
        }
    }
}
