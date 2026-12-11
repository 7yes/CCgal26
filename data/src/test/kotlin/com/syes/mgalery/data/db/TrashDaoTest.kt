package com.syes.mgalery.data.db

import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.testing.TestPager
import com.syes.mgalery.data.testing.PRIMARY
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TrashDaoTest {

    private lateinit var db: VeilDatabase
    private lateinit var mediaDao: MediaDao
    private lateinit var trashDao: TrashDao

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        mediaDao = db.mediaDao()
        trashDao = db.trashDao()
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `the bin shows readable trashed pictures, most recently trashed first`() = runTest {
        mediaDao.upsert(
            listOf(
                mediaEntity(1, isTrashed = true).copy(dateExpires = 100),
                mediaEntity(2, isTrashed = true).copy(dateExpires = 300),
                mediaEntity(3),
                mediaEntity(4, isTrashed = true, isAvailable = false).copy(dateExpires = 900),
            ),
        )

        assertEquals(listOf(2L, 1L), pageIds())
        assertEquals(2, trashDao.count(emptyList()).first())
    }

    @Test
    fun `lookups pick only pictures in the right state`() = runTest {
        mediaDao.upsert(
            listOf(
                mediaEntity(1),
                mediaEntity(2, isTrashed = true),
                mediaEntity(3, isAvailable = false),
            ),
        )

        assertEquals(listOf(1L), trashDao.trashable(listOf(1, 2, 3)).map { it.id })
        assertEquals(listOf(2L), trashDao.inBin(listOf(1, 2, 3)).map { it.id })
        assertEquals(listOf(2L), trashDao.allInBin(emptyList()).map { it.id })
        assertEquals(mediaEntity(2).uri, trashDao.allInBin(emptyList()).single().uri)
    }

    @Test
    fun `the log keeps only pictures MediaStore really trashed`() = runTest {
        mediaDao.upsert(listOf(mediaEntity(1, isTrashed = true), mediaEntity(2)))

        trashDao.log(listOf(1, 2, 99), now = 7)

        assertEquals(listOf(1L), trashDao.loggedIds())
        assertEquals(listOf(1L), trashDao.trashedByVeil().map { it.id })
    }

    @Test
    fun `restored pictures leave the log and deleted ones cascade`() = runTest {
        mediaDao.upsert(listOf(mediaEntity(1, isTrashed = true), mediaEntity(2, isTrashed = true)))
        trashDao.log(listOf(1, 2), now = 7)

        mediaDao.upsert(listOf(mediaEntity(1))) // restored by another app
        trashDao.pruneStale()
        mediaDao.delete(listOf(2))

        assertEquals(emptyList<Long>(), trashDao.loggedIds())
    }

    @Test
    fun `forgetting a volume clears only its log entries`() = runTest {
        mediaDao.upsert(
            listOf(
                mediaEntity(1, isTrashed = true),
                mediaEntity(2, isTrashed = true, volumeName = "1234-5678"),
            ),
        )
        trashDao.log(listOf(1, 2), now = 7)

        trashDao.forgetVolume(PRIMARY)

        assertEquals(listOf(2L), trashDao.loggedIds())
    }

    @Test
    fun `a picture trashed again elsewhere leaves the log`() = runTest {
        mediaDao.upsert(listOf(mediaEntity(1, isTrashed = true).copy(dateExpires = 100)))
        trashDao.log(listOf(1), now = 7)
        // Restored and trashed again by another app: MediaStore sets a new expiry.
        mediaDao.upsert(listOf(mediaEntity(1, isTrashed = true).copy(dateExpires = 200)))

        assertEquals(emptyList<Long>(), trashDao.trashedByVeil().map { it.id })
        trashDao.pruneStale()
        assertEquals(emptyList<Long>(), trashDao.loggedIds())
    }

    @Test
    fun `Veil trashing a picture again refreshes its log entry`() = runTest {
        mediaDao.upsert(listOf(mediaEntity(1, isTrashed = true).copy(dateExpires = 100)))
        trashDao.log(listOf(1), now = 7)
        mediaDao.upsert(listOf(mediaEntity(1, isTrashed = true).copy(dateExpires = 200)))

        trashDao.log(listOf(1), now = 8)

        assertEquals(listOf(1L), trashDao.trashedByVeil().map { it.id })
    }

    private suspend fun pageIds(): List<Long> {
        val page = TestPager(PagingConfig(pageSize = 50), trashDao.paged(emptyList())).refresh()
        return (page as PagingSource.LoadResult.Page).data.map { it.media.id }
    }
}
