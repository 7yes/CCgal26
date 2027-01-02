package com.syes.mgalery.data.db

import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.testing.TestPager
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaEntity
import com.syes.mgalery.domain.policy.PrivateBrowserPolicy
import com.syes.mgalery.domain.policy.VisibilityPolicy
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

/** The SQL rules against the domain policies (spec §4.3, §8), the ana + house case included. */
@RunWith(RobolectricTestRunner::class)
class PrivateVisibilityTest {

    private lateinit var db: VeilDatabase
    private lateinit var mediaDao: MediaDao
    private lateinit var tagDao: TagDao
    private lateinit var trashDao: TrashDao
    private var ana = 0L
    private var house = 0L
    private var beach = 0L
    private lateinit var tagsOf: Map<Long, Set<Long>>

    // Newest first = highest id (sortKey = id * 1000). 7 and 9 are in the bin, 8 is unavailable.
    private val pictures = (1L..6L).map { mediaEntity(it) } + listOf(
        mediaEntity(7, isTrashed = true),
        mediaEntity(8, isAvailable = false),
        mediaEntity(9, isTrashed = true),
    )

    private val revealSets: List<Set<Long>>
        get() = listOf(emptySet(), setOf(ana), setOf(house), setOf(ana, house))

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        mediaDao = db.mediaDao()
        tagDao = db.tagDao()
        trashDao = db.trashDao()
    }

    @After
    fun tearDown() = db.close()

    private suspend fun seed() {
        ana = tagDao.insert(TagEntity(name = "Private ana", isPrivate = true))
        house = tagDao.insert(TagEntity(name = "Private house", isPrivate = true))
        beach = tagDao.insert(TagEntity(name = "Beach", isPrivate = false))
        tagsOf = mapOf(
            1L to emptySet(),
            2L to setOf(ana),
            3L to setOf(ana, house),
            4L to setOf(house),
            5L to setOf(beach),
            6L to setOf(beach, ana),
            7L to setOf(ana),
            8L to setOf(ana),
            9L to emptySet(),
        )
        mediaDao.upsert(pictures)
        tagsOf.forEach { (id, tagIds) ->
            if (tagIds.isNotEmpty()) tagDao.assign(listOf(id), tagIds.toList())
        }
    }

    @Test
    fun `the timeline follows VisibilityPolicy for every reveal set`() = runTest {
        seed()
        for (revealed in revealSets) {
            assertEquals("revealed $revealed", expected(revealed), timeline(revealed))
        }
    }

    @Test
    fun `selection ana shows ana but hides ana plus house`() = runTest {
        seed()
        val shown = timeline(setOf(ana))

        assertTrue(2L in shown)
        assertFalse(3L in shown)
        assertTrue(mediaDao.isVisible(2, listOf(ana)))
        assertFalse(mediaDao.isVisible(3, listOf(ana)))
        assertFalse(mediaDao.isVisible(2, emptyList()))
    }

    @Test
    fun `positions agree with the filtered order`() = runTest {
        seed()
        for (revealed in revealSets) {
            timeline(revealed).forEachIndexed { index, id ->
                val row = checkNotNull(mediaDao.get(id))
                assertEquals(
                    index,
                    mediaDao.countBefore(null, false, row.sortKey, row.id, revealed.toList()),
                )
            }
        }
    }

    @Test
    fun `albums count and cover only visible pictures`() = runTest {
        seed()
        // Locked: 1 and 5 are visible; 6, the newest shown picture, is private.
        val locked = mediaDao.folders(emptyList()).first().single()
        assertEquals(2, locked.count)
        assertEquals(mediaEntity(5).uri, locked.coverUri)
        assertEquals(
            CollectionRow(count = 2, coverUri = mediaEntity(5).uri, latest = 5_000),
            mediaDao.collection(favoritesOnly = false, revealedIds = emptyList()).first(),
        )

        val revealed = mediaDao.folders(listOf(ana)).first().single()
        assertEquals(4, revealed.count)
        assertEquals(mediaEntity(6).uri, revealed.coverUri)
    }

    @Test
    fun `tag counts and tag search hide private pictures`() = runTest {
        seed()
        fun beachCount(revealed: List<Long>) =
            tagDao.tagsWithCounts(includeRegular = true, includePrivate = false, revealed)

        assertEquals(1, beachCount(emptyList()).first().single().count)
        assertEquals(2, beachCount(listOf(ana)).first().single().count)
        assertEquals(listOf(5L), mediaDao.pagedTagged(listOf(beach), 1, emptyList()).ids())
        assertEquals(listOf(6L, 5L), mediaDao.pagedTagged(listOf(beach), 1, listOf(ana)).ids())
        assertFalse(mediaDao.matchesTags(6, listOf(beach), 1, emptyList()))
        assertEquals(
            0,
            mediaDao.countBeforeTagged(listOf(beach), 1, 5_000, 5, emptyList()),
        )
    }

    @Test
    fun `the bin hides private pictures unless revealed`() = runTest {
        seed()

        assertEquals(listOf(9L), trashDao.paged(emptyList()).ids())
        assertEquals(listOf(9L, 7L), trashDao.paged(listOf(ana)).ids())
        assertEquals(1, trashDao.count(emptyList()).first())
        assertEquals(listOf(9L), trashDao.allInBin(emptyList()).map { it.id })
        // A selection the user made and auto-empty are not filtered.
        assertEquals(setOf(7L, 9L), trashDao.inBin(listOf(7, 9)).map { it.id }.toSet())
    }

    @Test
    fun `share uris skip hidden pictures`() = runTest {
        seed()
        assertEquals(
            listOf(mediaEntity(2).uri),
            mediaDao.visibleShareRows(listOf(2, 3), listOf(ana)).map { it.uri },
        )
    }

    @Test
    fun `Keys share rows are the shown private pictures, revealed or not, newest first`() =
        runTest {
            seed()

            // 2, 3 and 4 carry a private tag; 6 too (beach + ana); 1 and 5 have none; 7 and 9 are in
            // the bin and 8 is unavailable: all left out, whatever was asked.
            assertEquals(
                listOf(6L, 4L, 3L, 2L).map { mediaEntity(it).uri },
                mediaDao.privateShareRows((1L..9L).toList()).map { it.uri },
            )
            assertEquals(
                emptyList<String>(),
                mediaDao.privateShareRows(listOf(1, 5, 7, 8, 9)).map {
                    it.uri
                },
            )
            assertEquals(emptyList<String>(), mediaDao.privateShareRows(emptyList()).map { it.uri })
        }

    @Test
    fun `visible ids follow VisibilityPolicy for every reveal set`() = runTest {
        seed()
        for (revealed in revealSets) {
            assertEquals(
                "revealed $revealed",
                expected(revealed).toSet(),
                mediaDao.visibleIds(pictures.map { it.id }, revealed.toList()).toSet(),
            )
        }
    }

    @Test
    fun `rows say whether they carry a private tag`() = runTest {
        seed()
        val rows = mediaDao.paged(null, false, listOf(ana, house)).rows()

        assertEquals(
            mapOf(6L to true, 5L to false, 4L to true, 3L to true, 2L to true, 1L to false),
            rows.associate { it.media.id to it.hasPrivateTags },
        )
    }

    @Test
    fun `private browsing is inclusive and follows PrivateBrowserPolicy`() = runTest {
        seed()
        for (filter in listOf(null, ana, house)) {
            val expected = shown()
                .filter { PrivateBrowserPolicy.matches(privateTagsOf(it.id), filter) }
                .map { it.id }
            val order = mediaDao.pagedPrivate(filter).ids()
            assertEquals("filter $filter", expected, order)
            order.forEachIndexed { index, id ->
                val row = checkNotNull(mediaDao.get(id))
                assertEquals(index, mediaDao.countBeforePrivate(filter, row.sortKey, row.id))
                assertTrue(mediaDao.matchesPrivate(id, filter))
            }
        }
        // Spec §3.5: one tag matches whatever other private tags the picture has.
        assertEquals(listOf(4L, 3L), mediaDao.pagedPrivate(house).ids())
        assertFalse(mediaDao.matchesPrivate(7, null)) // in the bin
        assertFalse(mediaDao.matchesPrivate(1, null)) // no private tag
    }

    @Test
    fun `private tag counts are inclusive`() = runTest {
        seed()

        assertEquals(
            listOf("Private" to 0, "Private ana" to 3, "Private house" to 2),
            tagDao.privateTagsWithCounts().first().map { it.tag.name to it.count },
        )
    }

    private fun shown(): List<MediaEntity> = pictures
        .filter { !it.isTrashed && it.isAvailable }
        .sortedWith(compareByDescending<MediaEntity> { it.sortKey }.thenByDescending { it.id })

    private fun privateTagsOf(id: Long): Set<Long> =
        tagsOf.getValue(id).filterTo(HashSet()) { it == ana || it == house }

    private fun expected(revealed: Set<Long>): List<Long> = shown()
        .filter { VisibilityPolicy.isVisible(privateTagsOf(it.id), revealed) }
        .map { it.id }

    private suspend fun timeline(revealed: Set<Long>): List<Long> =
        mediaDao.paged(null, false, revealed.toList()).ids()

    private suspend fun PagingSource<Int, MediaWithFavorite>.rows(): List<MediaWithFavorite> {
        val page = TestPager(PagingConfig(pageSize = 50), this).refresh()
        return (page as PagingSource.LoadResult.Page).data
    }

    private suspend fun PagingSource<Int, MediaWithFavorite>.ids(): List<Long> =
        rows().map { it.media.id }
}
