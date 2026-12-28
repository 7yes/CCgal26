package com.syes.mgalery.data.sync

import com.syes.mgalery.data.db.CarriedTagEntity
import com.syes.mgalery.data.db.FavoriteEntity
import com.syes.mgalery.data.db.MEDIA_TYPE_IMAGE
import com.syes.mgalery.data.db.MEDIA_TYPE_VIDEO
import com.syes.mgalery.data.db.MediaDao
import com.syes.mgalery.data.db.TagEntity
import com.syes.mgalery.data.db.TrashDao
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.db.mediaFingerprint
import com.syes.mgalery.data.testing.FakeMediaStoreSource
import com.syes.mgalery.data.testing.InMemorySyncStateStore
import com.syes.mgalery.data.testing.PRIMARY
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaRow
import com.syes.mgalery.data.testing.videoRow
import com.syes.mgalery.domain.model.MediaAccess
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
    fun `incremental sync adds a video with its duration`() = runTest {
        source.add(mediaRow(1, generation = 1))
        syncer.sync()
        source.add(videoRow(2, generation = 5, durationMs = 8_000))

        syncer.sync()

        assertEquals(PRIMARY to 1L, source.scans.last())
        assertEquals(MEDIA_TYPE_VIDEO, dao.get(2)?.mediaType)
        assertEquals(8_000L, dao.get(2)?.durationMs)
        assertEquals(MEDIA_TYPE_IMAGE, dao.get(1)?.mediaType)
        assertNull(dao.get(1)?.durationMs)
    }

    @Test
    fun `a trashed video is mirrored as trashed`() = runTest {
        source.add(videoRow(2, generation = 3))
        syncer.sync()
        source.add(videoRow(2, generation = 6, isTrashed = true))

        syncer.sync()

        assertEquals(true, dao.get(2)?.isTrashed)
        assertEquals(MEDIA_TYPE_VIDEO, dao.get(2)?.mediaType)
    }

    @Test
    fun `a deleted video disappears through the ID scan, images stay`() = runTest {
        source.add(mediaRow(1, generation = 1), videoRow(2, generation = 2))
        syncer.sync()
        dao.addFavorite(FavoriteEntity(mediaId = 2, addedAt = 0))
        source.remove(2)

        syncer.sync()

        assertNull(dao.get(2))
        assertFalse(dao.isFavorite(2))
        assertNotNull(dao.get(1))
    }

    @Test
    fun `mixed images and videos are all indexed by ID`() = runTest {
        source.add(
            mediaRow(1, generation = 1),
            videoRow(2, generation = 2),
            mediaRow(3, generation = 3),
        )
        syncer.sync()
        source.skippedInScan = setOf(2L)
        source.add(videoRow(4, generation = 4))

        syncer.sync()

        assertEquals(setOf(1L, 2L, 3L, 4L), dao.idsIn(PRIMARY).toSet())
        assertEquals(MEDIA_TYPE_VIDEO, dao.get(4)?.mediaType)
    }

    @Test
    fun `the one-time rescan picks up videos on an image-only index and keeps app data`() =
        runTest {
            source.add(mediaRow(1, generation = 10), mediaRow(2, generation = 11))
            syncer.sync()
            dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))
            val regular = tag("Trip", isPrivate = false, mediaId = 1)
            val secret = tag("Ana", isPrivate = true, mediaId = 2)
            // An index built before videos: its cursor is current, but the old videos are older.
            stateStore.state = stateStore.state.copy(indexVersion = LEGACY_INDEX_VERSION)
            source.add(videoRow(3, generation = 2))

            syncer.sync()

            assertEquals(PRIMARY to null, source.scans.last())
            assertEquals(MEDIA_TYPE_VIDEO, dao.get(3)?.mediaType)
            assertNotNull(dao.get(1))
            assertNotNull(dao.get(2))
            assertTrue(dao.isFavorite(1))
            assertEquals(setOf(regular), tagIdsOf(1))
            assertEquals(setOf(secret), tagIdsOf(2))
            assertEquals(INDEX_VERSION, stateStore.state.indexVersion)

            syncer.sync()
            assertEquals(PRIMARY to 11L, source.scans.last())
        }

    @Test
    fun `a volume unmounted during the one-time rescan is fully scanned when it returns`() =
        runTest {
            source.mounted[CARD] = "s1"
            source.add(
                mediaRow(1, generation = 10),
                mediaRow(2, generation = 11, volumeName = CARD),
            )
            syncer.sync()
            stateStore.state = stateStore.state.copy(indexVersion = LEGACY_INDEX_VERSION)
            source.add(videoRow(3, generation = 2, volumeName = CARD))
            source.mounted.remove(CARD)
            syncer.sync()
            assertEquals(INDEX_VERSION, stateStore.state.indexVersion)
            source.mounted[CARD] = "s1"

            syncer.sync()

            assertEquals(CARD to null, source.scans.last { it.first == CARD })
            assertEquals(MEDIA_TYPE_VIDEO, dao.get(3)?.mediaType)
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
    fun `a failing volume keeps its rows and its old cursor, and is repaired next time`() =
        runTest {
            source.add(mediaRow(1), mediaRow(2))
            syncer.sync()
            val old = stateStore.state.cursors.getValue(PRIMARY)
            source.remove(1)
            source.failIds = true

            syncer.sync()

            assertNotNull(dao.get(1))
            assertEquals(old, stateStore.state.cursors[PRIMARY])
            source.failIds = false

            syncer.sync()

            assertEquals(PRIMARY to old.generation, source.scans.last())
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
        source.failIds = true
        // The scan indexes the rows, then the volume fails with no old cursor to keep: nothing
        // vouches for the volume's IDs. (A failure with a valid old cursor keeps it: see
        // MediaSyncerHardeningTest.)
        syncer.sync()
        dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))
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

    @Test
    fun `a private photo whose ID changes in a rebuild keeps its private tag`() = runTest {
        source.add(mediaRow(1), mediaRow(2, size = 2_000))
        syncer.sync()
        val ana = tag("Ana", isPrivate = true, mediaId = 1)
        // The rebuilt MediaStore gives the same file the ID 7.
        source.mounted[PRIMARY] = "v2"
        source.remove(1)
        source.add(mediaRow(7))

        syncer.sync()

        assertNull(dao.get(1))
        assertEquals(setOf(ana), tagIdsOf(7))
        // Carried private tags outlive the verified sync: a late re-index must stay private.
        assertEquals(listOf(CarriedTagEntity(PRIMARY, PHOTO, ana)), dao.carriedTags())
    }

    @Test
    fun `an ID reused by another file keeps its private tag, and the photo's new ID too`() =
        runTest {
            source.add(mediaRow(1))
            syncer.sync()
            val ana = tag("Ana", isPrivate = true, mediaId = 1)
            val beach = tag("Beach", isPrivate = false, mediaId = 1)
            source.mounted[PRIMARY] = "v2"
            source.add(mediaRow(1, size = 2_000), mediaRow(7))

            syncer.sync()

            // The other file is hidden (the safe mistake); the photo keeps every tag.
            assertEquals(setOf(ana), tagIdsOf(1))
            assertEquals(setOf(ana, beach), tagIdsOf(7))
        }

    @Test
    fun `a partial-access rebuild leaves the cursor unverified until full access`() = runTest {
        source.add(mediaRow(1), mediaRow(2, size = 2_000))
        syncer.sync()
        val ana = tag("Ana", isPrivate = true, mediaId = 1)
        // ID 1 now holds another file; the photo is 7, outside the partial selection.
        source.mounted[PRIMARY] = "v2"
        source.add(mediaRow(1, size = 3_000), mediaRow(7))
        access.current = MediaAccess.PARTIAL
        source.selected = setOf(1L, 2L)

        syncer.sync()

        assertEquals(false, stateStore.state.cursors.getValue(PRIMARY).verified)
        assertNull(dao.get(7))

        access.current = MediaAccess.FULL
        source.selected = null
        syncer.sync()

        assertEquals(setOf(ana), tagIdsOf(7))
        assertEquals(true, stateStore.state.cursors.getValue(PRIMARY).verified)
        assertEquals(listOf(CarriedTagEntity(PRIMARY, PHOTO, ana)), dao.carriedTags())
    }

    @Test
    fun `refresh after a rebuild keeps the tags of a picture that is gone`() = runTest {
        source.add(mediaRow(1))
        syncer.sync()
        val ana = tag("Ana", isPrivate = true, mediaId = 1)
        source.mounted[PRIMARY] = "v2"
        source.remove(1)

        assertTrue(syncer.refresh(listOf(1)))
        assertNull(dao.get(1))

        source.add(mediaRow(7))
        syncer.sync()
        assertEquals(setOf(ana), tagIdsOf(7))
    }

    @Test
    fun `a normal sync never copies tags to a new picture`() = runTest {
        source.add(mediaRow(1))
        syncer.sync()
        tag("Ana", isPrivate = true, mediaId = 1)
        // Another app copies the file: same size and pixels, new ID.
        source.add(mediaRow(7, generation = 10))

        syncer.sync()

        assertEquals(emptySet<Long>(), tagIdsOf(7))
    }

    @Test
    fun `a private photo re-indexed late after a rebuild stays private in a normal sync`() =
        runTest {
            val ana = privatePhotoMissedByARebuild()

            // MediaStore re-indexes the photo later, under a new ID: a normal sync.
            source.add(mediaRow(7, generation = 10))
            syncer.sync()

            assertEquals(setOf(ana), tagIdsOf(7))
        }

    @Test
    fun `a private photo re-indexed late after a rebuild stays private in a verifying sync`() =
        runTest {
            val ana = privatePhotoMissedByARebuild()

            source.mounted[PRIMARY] = "v3"
            source.add(mediaRow(7, generation = 10))
            syncer.sync()

            assertEquals(setOf(ana), tagIdsOf(7))
        }

    @Test
    fun `a private photo deleted elsewhere and added back keeps its private tag`() = runTest {
        source.add(mediaRow(1))
        syncer.sync()
        val ana = tag("Ana", isPrivate = true, mediaId = 1)
        tag("Beach", isPrivate = false, mediaId = 1)
        source.remove(1)
        syncer.sync()
        assertNull(dao.get(1))

        source.add(mediaRow(9, generation = 10))
        syncer.sync()

        // Regular tags aren't carried outside a verifying sync.
        assertEquals(setOf(ana), tagIdsOf(9))
    }

    @Test
    fun `a private photo moved by another app within one sync keeps its private tag`() = runTest {
        source.add(mediaRow(1))
        syncer.sync()
        val ana = tag("Ana", isPrivate = true, mediaId = 1)
        // Copied to a new ID, then the original deleted.
        source.remove(1)
        source.add(mediaRow(9, generation = 10))

        syncer.sync()

        assertEquals(setOf(ana), tagIdsOf(9))
    }

    @Test
    fun `a private photo moved to another volume keeps its private tag`() = runTest {
        source.mounted[CARD] = "s1"
        source.add(mediaRow(1, volumeName = CARD))
        syncer.sync()
        val ana = tag("Ana", isPrivate = true, mediaId = 1)
        // Primary syncs first: the new row is stored before the card's row is dropped.
        source.remove(1)
        source.add(mediaRow(9, generation = 10))

        syncer.sync()

        assertNull(dao.get(1))
        assertEquals(setOf(ana), tagIdsOf(9))
    }

    @Test
    fun `a private photo that left a volume comes back on another one still private`() = runTest {
        source.mounted[CARD] = "s1"
        source.add(mediaRow(1, volumeName = CARD))
        syncer.sync()
        val ana = tag("Ana", isPrivate = true, mediaId = 1)
        source.remove(1)
        syncer.sync()

        source.add(mediaRow(9, generation = 10))
        syncer.sync()

        assertEquals(setOf(ana), tagIdsOf(9))
    }

    @Test
    fun `under partial access an edit by another app keeps the picture's app data`() = runTest {
        source.add(mediaRow(1), mediaRow(2, size = 2_000))
        syncer.sync()
        access.current = MediaAccess.PARTIAL
        source.selected = setOf(1L)
        source.mounted[PRIMARY] = "v2"
        syncer.sync()
        assertEquals(false, stateStore.state.cursors.getValue(PRIMARY).verified)
        dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))
        val beach = tag("Beach", isPrivate = false, mediaId = 1)
        source.add(mediaRow(1, generation = 10, size = 3_000))

        syncer.sync()

        assertTrue(dao.isFavorite(1))
        assertEquals(setOf(beach), tagIdsOf(1))
        assertEquals(mediaFingerprint(3_000, 4_000, 3_000), dao.get(1)?.fingerprint)
    }

    @Test
    fun `under partial access a row the last check couldn't see is still verified`() = runTest {
        source.add(mediaRow(1), mediaRow(2, size = 2_000))
        syncer.sync()
        dao.addFavorite(FavoriteEntity(mediaId = 2, addedAt = 0))
        access.current = MediaAccess.PARTIAL
        source.selected = setOf(1L)
        source.mounted[PRIMARY] = "v2"
        syncer.sync()
        assertEquals(false, dao.get(2)?.isAvailable)
        // ID 2 now holds another file, and the user adds it to the selection.
        source.add(mediaRow(2, size = 5_000))
        source.selected = setOf(1L, 2L)

        syncer.sync()

        assertFalse(dao.isFavorite(2))
        assertEquals(true, dao.get(2)?.isAvailable)
        assertEquals(false, stateStore.state.cursors.getValue(PRIMARY).verified)
    }

    @Test
    fun `a cursor migrated from M3 under partial access verifies every row`() = runTest {
        source.add(mediaRow(1))
        access.current = MediaAccess.PARTIAL
        source.selected = setOf(1L)
        syncer.sync()
        dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))
        // M3 never compared fingerprints: ID 1 may already hold another file.
        stateStore.state = SyncState(
            access = MediaAccess.PARTIAL,
            cursors = mapOf(PRIMARY to VolumeCursor("v1", 1, verified = false)),
            fromLegacy = true,
        )
        source.add(mediaRow(1, size = 2_000))

        syncer.sync()

        assertFalse(dao.isFavorite(1))
        assertEquals(false, stateStore.state.fromLegacy)
    }

    @Test
    fun `a private photo moved in two passes keeps its private tag`() = runTest {
        source.add(mediaRow(1))
        syncer.sync()
        val ana = tag("Ana", isPrivate = true, mediaId = 1)
        // Another app copies the file; Veil syncs before it deletes the original.
        source.add(mediaRow(9, generation = 10))
        syncer.sync()
        source.remove(1)

        syncer.sync()

        assertNull(dao.get(1))
        assertEquals(setOf(ana), tagIdsOf(9))
    }

    @Test
    fun `a private photo moved to another volume in two passes keeps its private tag`() = runTest {
        source.mounted[CARD] = "s1"
        source.add(mediaRow(1, volumeName = CARD))
        syncer.sync()
        val ana = tag("Ana", isPrivate = true, mediaId = 1)
        source.add(mediaRow(9, generation = 10))
        syncer.sync()
        source.remove(1)

        syncer.sync()

        assertEquals(setOf(ana), tagIdsOf(9))
    }

    @Test
    fun `a copy first indexed while empty inherits once its size is known`() = runTest {
        assertIncompleteCopyInherits(mediaRow(9, generation = 10, size = 0))
    }

    @Test
    fun `a copy first indexed without pixel size inherits once it is known`() = runTest {
        assertIncompleteCopyInherits(mediaRow(9, generation = 10).copy(width = 0, height = 0))
    }

    @Test
    fun `under partial access a moved photo picked later inherits the hidden row's tag`() =
        runTest {
            source.add(mediaRow(1), mediaRow(2, size = 2_000))
            syncer.sync()
            val ana = tag("Ana", isPrivate = true, mediaId = 1)
            access.current = MediaAccess.PARTIAL
            source.selected = setOf(2L)
            syncer.sync()
            assertEquals(false, dao.get(1)?.isAvailable)
            // Moved by another app (new ID), then picked in the system picker.
            source.remove(1)
            source.add(mediaRow(9, generation = 10))
            source.selected = setOf(2L, 9L)

            syncer.sync()

            assertEquals(setOf(ana), tagIdsOf(9))
        }

    @Test
    fun `a private tag removed by hand is not given back after an ID change`() = runTest {
        source.add(mediaRow(1))
        syncer.sync()
        val ana = tag("Ana", isPrivate = true, mediaId = 1)
        source.remove(1)
        syncer.sync()
        source.add(mediaRow(9, generation = 10))
        syncer.sync()
        assertEquals(setOf(ana), tagIdsOf(9))
        db.tagDao().remove(listOf(9), listOf(ana))
        source.remove(9)
        source.add(mediaRow(11, generation = 20))

        syncer.sync()

        assertEquals(emptySet<Long>(), tagIdsOf(11))
    }

    /** Photo 1 (Ana) is copied while incomplete, the original deleted, the copy completed. */
    private suspend fun assertIncompleteCopyInherits(incomplete: MediaRow) {
        source.add(mediaRow(1))
        syncer.sync()
        val ana = tag("Ana", isPrivate = true, mediaId = 1)
        source.add(incomplete)
        syncer.sync()
        source.remove(1)
        syncer.sync()
        assertEquals(emptySet<Long>(), tagIdsOf(9))

        source.add(mediaRow(9, generation = 20))
        syncer.sync()

        assertEquals(setOf(ana), tagIdsOf(9))
    }

    /** Tags photo 1 Ana; a rebuild (v2) hasn't re-indexed it when Veil syncs. Returns Ana. */
    private suspend fun privatePhotoMissedByARebuild(): Long {
        source.add(mediaRow(1), mediaRow(2, size = 2_000))
        syncer.sync()
        val ana = tag("Ana", isPrivate = true, mediaId = 1)
        source.mounted[PRIMARY] = "v2"
        source.remove(1)
        syncer.sync()
        assertNull(dao.get(1))
        assertEquals(true, stateStore.state.cursors.getValue(PRIMARY).verified)
        return ana
    }

    private suspend fun tag(name: String, isPrivate: Boolean, mediaId: Long): Long {
        val tagId = db.tagDao().insert(TagEntity(name = name, isPrivate = isPrivate))
        db.tagDao().assign(listOf(mediaId), listOf(tagId))
        return tagId
    }

    private suspend fun tagIdsOf(mediaId: Long): Set<Long> =
        db.tagDao().tagsOf(mediaId, includeRegular = true, includePrivate = true).first()
            .mapTo(HashSet()) { it.id }

    private companion object {
        /** A removable volume (an SD card). */
        const val CARD = "1234-5678"

        /** The fingerprint of a default [mediaRow]. */
        val PHOTO = mediaFingerprint(1_000, 4_000, 3_000)
    }
}
