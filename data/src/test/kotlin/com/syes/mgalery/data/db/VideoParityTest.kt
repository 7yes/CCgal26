package com.syes.mgalery.data.db

import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.testing.TestPager
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Videos trash, favorite and tag exactly like photos (bin, Favorites, tag search, private rule). */
@RunWith(RobolectricTestRunner::class)
class VideoParityTest {

    private lateinit var db: VeilDatabase
    private lateinit var mediaDao: MediaDao
    private lateinit var tagDao: TagDao
    private lateinit var trashDao: TrashDao

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        mediaDao = db.mediaDao()
        tagDao = db.tagDao()
        trashDao = db.trashDao()
    }

    @After
    fun tearDown() = db.close()

    private fun video(id: Long, isTrashed: Boolean = false) = mediaEntity(
        id,
        isTrashed = isTrashed,
        mediaType = MEDIA_TYPE_VIDEO,
        durationMs = 12_000,
        mimeType = "video/mp4",
    )

    @Test
    fun `the bin lists trashed videos with photos, most recently trashed first`() = runTest {
        mediaDao.upsert(
            listOf(
                video(1, isTrashed = true).copy(dateExpires = 100),
                mediaEntity(2, isTrashed = true).copy(dateExpires = 200),
                video(3, isTrashed = true).copy(dateExpires = 300),
                video(4),
            ),
        )

        assertEquals(listOf(3L, 2L, 1L), binIds())
        assertEquals(3, trashDao.count(emptyList()).first())
        assertEquals(listOf(4L), trashDao.trashable(listOf(1, 2, 3, 4)).map { it.id })
        assertEquals(setOf(1L, 3L), trashDao.inBin(listOf(1, 3, 4)).map { it.id }.toSet())
    }

    @Test
    fun `the log follows trashedByVeil for videos like photos`() = runTest {
        mediaDao.upsert(
            listOf(video(1, isTrashed = true).copy(dateExpires = 100), video(2, isTrashed = true)),
        )
        trashDao.log(listOf(1, 2), now = 7)
        assertEquals(listOf(1L, 2L), trashDao.trashedByVeil().map { it.id }.sorted())

        // Trashed again by another app: a new expiry takes it out of auto-empty.
        mediaDao.upsert(listOf(video(1, isTrashed = true).copy(dateExpires = 200)))
        assertEquals(listOf(2L), trashDao.trashedByVeil().map { it.id })

        mediaDao.upsert(listOf(video(2))) // restored
        trashDao.pruneStale()
        assertEquals(emptyList<Long>(), trashDao.loggedIds())
    }

    @Test
    fun `a private video stays hidden in the bin until its tag is revealed`() = runTest {
        val ana = tagDao.insert(TagEntity(name = "Private ana", isPrivate = true))
        mediaDao.upsert(listOf(video(1, isTrashed = true), video(2, isTrashed = true)))
        tagDao.assign(listOf(1), listOf(ana))

        assertEquals(listOf(2L), binIds(emptyList()))
        assertEquals(listOf(2L, 1L), binIds(listOf(ana)))
        assertEquals(listOf(2L), trashDao.allInBin(emptyList()).map { it.id })
        assertEquals(1, trashDao.count(emptyList()).first())
        // The user's own selection and auto-empty are not filtered.
        assertEquals(setOf(1L, 2L), trashDao.inBin(listOf(1, 2)).map { it.id }.toSet())
    }

    @Test
    fun `favorites toggle for videos and the Favorites collection counts them`() = runTest {
        mediaDao.upsert(listOf(mediaEntity(1), video(2), video(3)))

        mediaDao.toggleFavorites(listOf(2, 3), now = 5)

        assertTrue(mediaDao.isFavorite(2))
        assertEquals(listOf(3L, 2L), mediaDao.paged(null, true, emptyList()).ids())
        assertEquals(
            2,
            mediaDao.collection(favoritesOnly = true, revealedIds = emptyList()).first().count,
        )
        mediaDao.toggleFavorites(listOf(2, 3), now = 6)
        assertFalse(mediaDao.isFavorite(3))
    }

    @Test
    fun `tag search returns videos and tag counts count them`() = runTest {
        val beach = tagDao.insert(TagEntity(name = "Beach", isPrivate = false))
        val sun = tagDao.insert(TagEntity(name = "Sun", isPrivate = false))
        mediaDao.upsert(listOf(mediaEntity(1), video(2), video(3), video(4, isTrashed = true)))
        tagDao.assign(listOf(1, 2, 3, 4), listOf(beach))
        tagDao.assign(listOf(2), listOf(sun))

        assertEquals(listOf(3L, 2L, 1L), mediaDao.pagedTagged(listOf(beach), 1, emptyList()).ids())
        assertEquals(
            listOf(2L),
            mediaDao.pagedTagged(listOf(beach, sun), 2, emptyList()).ids(),
        )
        assertTrue(mediaDao.matchesTags(2, listOf(beach, sun), 2, emptyList()))
        val counts = tagDao.tagsWithCounts(true, false, emptyList()).first()
            .associate { it.tag.name to it.count }
        assertEquals(mapOf("Beach" to 3, "Sun" to 1), counts)
    }

    @Test
    fun `a private video is hidden while locked and shown by Keys browsing`() = runTest {
        val ana = tagDao.insert(TagEntity(name = "Private ana", isPrivate = true))
        mediaDao.upsert(listOf(mediaEntity(1), video(2)))
        tagDao.assign(listOf(2), listOf(ana))

        assertEquals(listOf(1L), mediaDao.paged(null, false, emptyList()).ids())
        assertEquals(listOf(2L, 1L), mediaDao.paged(null, false, listOf(ana)).ids())
        assertFalse(mediaDao.isVisible(2, emptyList()))
        assertEquals(listOf(2L), mediaDao.pagedPrivate(null).ids())
        assertEquals(listOf(2L), mediaDao.pagedPrivate(ana).ids())
        assertTrue(mediaDao.matchesPrivate(2, ana))
        assertEquals(
            listOf("Private ana" to 1),
            tagDao.privateTagsWithCounts().first().filter { it.count > 0 }
                .map { it.tag.name to it.count },
        )
    }

    private suspend fun binIds(revealed: List<Long> = emptyList()): List<Long> {
        val page = TestPager(PagingConfig(pageSize = 50), trashDao.paged(revealed)).refresh()
        return (page as PagingSource.LoadResult.Page).data.map { it.media.id }
    }

    private suspend fun PagingSource<Int, MediaWithFavorite>.ids(): List<Long> {
        val page = TestPager(PagingConfig(pageSize = 50), this).refresh()
        return (page as PagingSource.LoadResult.Page).data.map { it.media.id }
    }
}
