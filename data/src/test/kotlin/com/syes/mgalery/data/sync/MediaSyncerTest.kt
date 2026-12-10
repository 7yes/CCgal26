package com.syes.mgalery.data.sync

import com.syes.mgalery.data.db.FavoriteEntity
import com.syes.mgalery.data.db.MediaDao
import com.syes.mgalery.data.db.TrashDao
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.db.mediaFingerprint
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

@RunWith(RobolectricTestRunner::class)
class MediaSyncerTest {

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

    @Test
    fun `refresh re-reads changed pictures and drops deleted ones`() = runTest {
        source.add(mediaRow(1), mediaRow(2))
        syncer.sync()
        // Same generation on purpose: only a targeted re-read can see this change.
        source.add(mediaRow(1, generation = 1, isTrashed = true))
        source.remove(2)

        assertTrue(syncer.refresh(listOf(1, 2)))

        assertEquals(true, dao.get(1)?.isTrashed)
        assertNull(dao.get(2))
    }

    @Test
    fun `refresh does nothing without photo access`() = runTest {
        source.add(mediaRow(1))
        syncer.sync()
        access.current = MediaAccess.NONE
        source.remove(1)

        assertFalse(syncer.refresh(listOf(1)))
        assertNotNull(dao.get(1))
    }

    @Test
    fun `sync forgets the trash log of pictures restored elsewhere`() = runTest {
        source.add(mediaRow(1, isTrashed = true))
        syncer.sync()
        trashDao.log(listOf(1), now = 0)
        source.add(mediaRow(1, generation = 10))

        syncer.sync()

        assertEquals(emptyList<Long>(), trashDao.loggedIds())
    }

    @Test
    fun `a new MediaStore version clears the volume's trash log`() = runTest {
        source.add(mediaRow(1, isTrashed = true))
        syncer.sync()
        trashDao.log(listOf(1), now = 0)
        source.mounted[PRIMARY] = "v2"

        syncer.sync()

        assertEquals(true, dao.get(1)?.isTrashed)
        assertEquals(emptyList<Long>(), trashDao.loggedIds())
    }

    @Test
    fun `refresh after a MediaStore version change forgets the volume's trash log`() = runTest {
        source.add(mediaRow(1, isTrashed = true))
        syncer.sync()
        trashDao.log(listOf(1), now = 0)
        source.mounted[PRIMARY] = "v2"

        assertTrue(syncer.refresh(listOf(1)))

        assertEquals(emptyList<Long>(), trashDao.loggedIds())
        // Only sync() moves the cursors.
        assertEquals(VolumeCursor("v1", 1), stateStore.state.cursors[PRIMARY])
    }

    @Test
    fun `refresh forgets the trash log of a volume without a cursor`() = runTest {
        source.add(mediaRow(1, isTrashed = true))
        source.failIds = true
        syncer.sync() // The scan indexes the row, then the volume fails: no cursor.
        trashDao.log(listOf(1), now = 0)
        source.failIds = false

        assertTrue(syncer.refresh(listOf(1)))

        assertEquals(emptyList<Long>(), trashDao.loggedIds())
    }

    @Test
    fun `refresh hides rows on an unmounted volume`() = runTest {
        source.mounted["1234-5678"] = "s1"
        source.add(mediaRow(1, volumeName = "1234-5678", isTrashed = true))
        syncer.sync()
        trashDao.log(listOf(1), now = 0)
        source.mounted.remove("1234-5678")

        assertTrue(syncer.refresh(listOf(1)))

        assertEquals(false, dao.get(1)?.isAvailable)
        assertTrue(trashDao.trashedByVeil().isEmpty())
    }

    @Test
    fun `refresh under partial access hides gone rows and keeps their favorites`() = runTest {
        source.add(mediaRow(1), mediaRow(2))
        syncer.sync()
        dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))
        access.current = MediaAccess.PARTIAL
        source.selected = setOf(2L)

        assertTrue(syncer.refresh(listOf(1, 2)))

        assertEquals(false, dao.get(1)?.isAvailable)
        assertTrue(dao.isFavorite(1))
        assertEquals(true, dao.get(2)?.isAvailable)
    }

    @Test
    fun `an ID reused after a MediaStore rebuild drops the old picture's favorite`() = runTest {
        source.add(mediaRow(1))
        syncer.sync()
        dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))
        // The rebuilt MediaStore gives ID 1 to another file.
        source.mounted[PRIMARY] = "v2"
        source.add(mediaRow(1, size = 2_000))

        syncer.sync()

        assertFalse(dao.isFavorite(1))
        assertEquals(mediaFingerprint(2_000, 4_000, 3_000), dao.get(1)?.fingerprint)
    }

    @Test
    fun `the same picture keeps its favorite across a MediaStore rebuild`() = runTest {
        source.add(mediaRow(1))
        syncer.sync()
        dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))
        source.mounted[PRIMARY] = "v2"

        syncer.sync()

        assertTrue(dao.isFavorite(1))
    }

    @Test
    fun `an edit by another app keeps the picture's favorite`() = runTest {
        source.add(mediaRow(1))
        syncer.sync()
        dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))
        source.add(mediaRow(1, generation = 10, size = 2_000))

        syncer.sync()

        assertTrue(dao.isFavorite(1))
        assertEquals(mediaFingerprint(2_000, 4_000, 3_000), dao.get(1)?.fingerprint)
    }

    @Test
    fun `refresh after a rebuild drops the app data of a reused ID`() = runTest {
        source.add(mediaRow(1))
        syncer.sync()
        dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))
        source.mounted[PRIMARY] = "v2"
        source.add(mediaRow(1, size = 2_000))

        assertTrue(syncer.refresh(listOf(1)))

        assertFalse(dao.isFavorite(1))
    }

    @Test
    fun `an ID reused on another volume while a card was out drops its trash log`() = runTest {
        source.mounted["1234-5678"] = "s1"
        source.add(mediaRow(2, volumeName = "1234-5678", isTrashed = true))
        syncer.sync()
        trashDao.log(listOf(2), now = 0)
        // The card is unmounted, then a rebuilt MediaStore gives ID 2 to a picture on primary.
        source.mounted.remove("1234-5678")
        source.mounted[PRIMARY] = "v2"
        source.add(mediaRow(2, isTrashed = true))

        syncer.sync()

        assertEquals(PRIMARY, dao.get(2)?.volumeName)
        assertEquals(emptyList<Long>(), trashDao.loggedIds())
    }

    @Test
    fun `a card that was only unmounted keeps its cursor, favorites and trash log`() = runTest {
        source.mounted[CARD] = "s1"
        source.add(
            mediaRow(1),
            mediaRow(2, volumeName = CARD),
            mediaRow(3, volumeName = CARD, isTrashed = true),
        )
        syncer.sync()
        dao.addFavorite(FavoriteEntity(mediaId = 2, addedAt = 0))
        trashDao.log(listOf(3), now = 0)
        source.mounted.remove(CARD)
        syncer.sync()
        val cursorWhileOut = stateStore.state.cursors[CARD]
        // Back with the same MediaStore version; picture 2 was edited on another device.
        source.mounted[CARD] = "s1"
        source.add(mediaRow(2, generation = 10, volumeName = CARD, size = 2_000))

        syncer.sync()

        assertTrue(dao.isFavorite(2))
        assertEquals(mediaFingerprint(2_000, 4_000, 3_000), dao.get(2)?.fingerprint)
        assertEquals(listOf(3L), trashDao.loggedIds())
        assertEquals(VolumeCursor("s1", 3), cursorWhileOut)
        assertEquals(CARD to 3L, source.scans.last())
    }

    @Test
    fun `a card that comes back with another MediaStore version is not trusted`() = runTest {
        source.mounted[CARD] = "s1"
        source.add(
            mediaRow(1),
            mediaRow(2, volumeName = CARD),
            mediaRow(3, volumeName = CARD, isTrashed = true),
        )
        syncer.sync()
        dao.addFavorite(FavoriteEntity(mediaId = 2, addedAt = 0))
        trashDao.log(listOf(3), now = 0)
        source.mounted.remove(CARD)
        syncer.sync()
        // Back with a rebuilt MediaStore, which gave ID 2 to another file.
        source.mounted[CARD] = "s2"
        source.add(mediaRow(2, volumeName = CARD, size = 2_000))

        syncer.sync()

        assertFalse(dao.isFavorite(2))
        assertEquals(mediaFingerprint(2_000, 4_000, 3_000), dao.get(2)?.fingerprint)
        assertEquals(emptyList<Long>(), trashDao.loggedIds())
        assertEquals(CARD to null, source.scans.last())
        assertEquals(VolumeCursor("s2", 3), stateStore.state.cursors[CARD])
    }

    @Test
    fun `a verifying sync checks rows the scan skipped`() = runTest {
        source.add(mediaRow(1), mediaRow(2))
        syncer.sync()
        dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))
        // The rebuilt MediaStore gives ID 1 to another file, and the long scan skips it.
        source.mounted[PRIMARY] = "v2"
        source.add(mediaRow(1, size = 2_000))
        source.skippedInScan = setOf(1L)

        syncer.sync()

        assertFalse(dao.isFavorite(1))
        assertEquals(mediaFingerprint(2_000, 4_000, 3_000), dao.get(1)?.fingerprint)
        assertEquals(VolumeCursor("v2", 2), stateStore.state.cursors[PRIMARY])
    }

    @Test
    fun `the sync after a failed one verifies the volume's rows`() = runTest {
        source.add(mediaRow(1), mediaRow(2))
        syncer.sync()
        dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))
        source.failIds = true
        syncer.sync() // No cursor: nothing vouches for the volume's IDs any more.
        source.failIds = false
        source.add(mediaRow(1, size = 2_000))

        syncer.sync()

        assertFalse(dao.isFavorite(1))
        assertEquals(mediaFingerprint(2_000, 4_000, 3_000), dao.get(1)?.fingerprint)
    }

    @Test
    fun `a picture trashed again elsewhere while Veil was away leaves the trash log`() = runTest {
        source.add(mediaRow(1, isTrashed = true, dateExpires = 100))
        syncer.sync()
        trashDao.log(listOf(1), now = 0)
        // Restored and trashed again by another app: MediaStore sets a new expiry.
        source.add(mediaRow(1, generation = 10, isTrashed = true, dateExpires = 200))

        syncer.sync()

        assertEquals(emptyList<Long>(), trashDao.loggedIds())
    }

    private companion object {
        /** A removable volume (an SD card). */
        const val CARD = "1234-5678"
    }
}
