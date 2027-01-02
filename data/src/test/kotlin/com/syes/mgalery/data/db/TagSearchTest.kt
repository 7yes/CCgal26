package com.syes.mgalery.data.db

import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.testing.TestPager
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaEntity
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TagSearchTest {

    private lateinit var db: VeilDatabase
    private lateinit var mediaDao: MediaDao
    private lateinit var tagDao: TagDao

    // 2 and 3 tie on date; 5 is trashed and 6 unavailable, so the search must hide them.
    private val pictures = listOf(
        mediaEntity(1, sortKey = 100),
        mediaEntity(2, sortKey = 300),
        mediaEntity(3, sortKey = 300),
        mediaEntity(4, sortKey = 50),
        mediaEntity(5, sortKey = 400, isTrashed = true),
        mediaEntity(6, sortKey = 500, isAvailable = false),
    )

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        mediaDao = db.mediaDao()
        tagDao = db.tagDao()
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `AND search follows the rule, newest first, for every combination`() = runTest {
        val (a, b, c) = listOf("A", "B", "C").map {
            tagDao.insert(TagEntity(name = it, isPrivate = false))
        }
        val tagsOf = mapOf(
            1L to setOf(a, b),
            2L to setOf(a),
            3L to setOf(a, b, c),
            4L to setOf(b),
            5L to setOf(a, b),
            6L to setOf(a, b),
        )
        mediaDao.upsert(pictures)
        tagsOf.forEach { (mediaId, tagIds) -> tagDao.assign(listOf(mediaId), tagIds.toList()) }

        val selections =
            listOf(setOf(a), setOf(b), setOf(c), setOf(a, b), setOf(a, c), setOf(a, b, c))
        for (selection in selections) {
            assertEquals(
                "tags $selection",
                expected(selection, tagsOf),
                pageIds(selection.toList()),
            )
        }
    }

    @Test
    fun `positions and matches agree with the paged order`() = runTest {
        mediaDao.upsert(pictures)
        val a = tagDao.insert(TagEntity(name = "A", isPrivate = false))
        tagDao.assign(listOf(1, 2, 3, 5), listOf(a))
        val order = pageIds(listOf(a))

        assertEquals(listOf(3L, 2L, 1L), order)
        order.forEachIndexed { index, id ->
            val row = checkNotNull(mediaDao.get(id))
            assertEquals(
                index,
                mediaDao.countBeforeTagged(listOf(a), 1, row.sortKey, row.id, emptyList()),
            )
        }
        assertTrue(mediaDao.matchesTags(1, listOf(a), 1, emptyList()))
        assertFalse(mediaDao.matchesTags(4, listOf(a), 1, emptyList()))
        assertFalse(mediaDao.matchesTags(5, listOf(a), 1, emptyList())) // trashed
    }

    @Test
    fun `a repeated tag ID counts once and an unknown one matches nothing`() = runTest {
        mediaDao.upsert(pictures)
        val a = tagDao.insert(TagEntity(name = "A", isPrivate = false))
        tagDao.assign(listOf(1, 2), listOf(a))

        assertEquals(listOf(2L, 1L), pageIds(listOf(a, a), tagCount = 1))
        assertEquals(emptyList<Long>(), pageIds(listOf(a, 99)))
    }

    /** Spec §3.3 in Kotlin: visible, carries every selected tag, newest first (ties: id). */
    private fun expected(selection: Set<Long>, tagsOf: Map<Long, Set<Long>>): List<Long> = pictures
        .filter { !it.isTrashed && it.isAvailable }
        .filter { tagsOf.getValue(it.id).containsAll(selection) }
        .sortedWith(compareByDescending<MediaEntity> { it.sortKey }.thenByDescending { it.id })
        .map { it.id }

    private suspend fun pageIds(tagIds: List<Long>, tagCount: Int = tagIds.size): List<Long> {
        val source = mediaDao.pagedTagged(tagIds, tagCount, emptyList())
        val page = TestPager(PagingConfig(pageSize = 50), source).refresh()
        return (page as PagingSource.LoadResult.Page).data.map { it.media.id }
    }
}
