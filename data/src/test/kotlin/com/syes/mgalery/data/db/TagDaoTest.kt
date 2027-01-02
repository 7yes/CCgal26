package com.syes.mgalery.data.db

import android.database.sqlite.SQLiteConstraintException
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaEntity
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.policy.TagNamePolicy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TagDaoTest {

    private lateinit var db: VeilDatabase
    private lateinit var mediaDao: MediaDao
    private lateinit var tagDao: TagDao

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        mediaDao = db.mediaDao()
        tagDao = db.tagDao()
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `a new database has only the built-in Private tag`() = runTest {
        assertEquals(
            listOf(
                TagEntity(
                    id = Tag.PRIVATE_ID,
                    name = TagNamePolicy.BUILT_IN_PRIVATE_NAME,
                    isPrivate = true,
                    isBuiltIn = true,
                ),
            ),
            tagDao.tags(includeRegular = true, includePrivate = true).first(),
        )
    }

    @Test
    fun `names are unique ignoring case`() = runTest {
        tagDao.insert(TagEntity(name = "Beach", isPrivate = false))

        val failure = runCatching {
            tagDao.insert(TagEntity(name = "BEACH", isPrivate = true))
        }.exceptionOrNull()

        assertTrue(failure is SQLiteConstraintException)
    }

    @Test
    fun `a tag can be renamed to its own name in another case`() = runTest {
        val beach = tagDao.insert(TagEntity(name = "beach", isPrivate = false))

        assertEquals(1, tagDao.rename(beach, "Beach"))

        assertEquals(
            listOf(TagEntity(beach, "Beach", isPrivate = false)),
            tagDao.tags(includeRegular = true, includePrivate = false).first(),
        )
    }

    @Test
    fun `scopes list regular or private tags by name`() = runTest {
        tagDao.insert(TagEntity(name = "city", isPrivate = false))
        tagDao.insert(TagEntity(name = "Beach", isPrivate = false))
        tagDao.insert(TagEntity(name = "Ana", isPrivate = true))

        assertEquals(
            listOf("Beach", "city"),
            tagDao.tags(includeRegular = true, includePrivate = false).first().map { it.name },
        )
        assertEquals(
            listOf("Ana", "Private"),
            tagDao.tags(includeRegular = false, includePrivate = true).first().map { it.name },
        )
    }

    @Test
    fun `counts include only pictures the gallery shows`() = runTest {
        mediaDao.upsert(
            listOf(
                mediaEntity(1),
                mediaEntity(2, isTrashed = true),
                mediaEntity(3, isAvailable = false),
                mediaEntity(4),
            ),
        )
        val beach = tagDao.insert(TagEntity(name = "Beach", isPrivate = false))
        tagDao.assign(listOf(1, 2, 3), listOf(beach))

        assertEquals(
            listOf(TagCountRow(TagEntity(beach, "Beach", isPrivate = false), count = 1)),
            tagDao.tagsWithCounts(
                includeRegular = true,
                includePrivate = false,
                revealedIds = emptyList(),
            ).first(),
        )
    }

    @Test
    fun `assign skips pictures that left the index and can repeat`() = runTest {
        mediaDao.upsert(listOf(mediaEntity(1)))
        val beach = tagDao.insert(TagEntity(name = "Beach", isPrivate = false))

        tagDao.assign(listOf(1, 99), listOf(beach))
        tagDao.assign(listOf(1), listOf(beach))

        assertEquals(
            mapOf(beach to 1),
            tagDao.counts(listOf(1, 99)).first().associate { it.tagId to it.count },
        )
    }

    @Test
    fun `counts per tag for a selection`() = runTest {
        mediaDao.upsert(listOf(mediaEntity(1), mediaEntity(2), mediaEntity(3)))
        val beach = tagDao.insert(TagEntity(name = "Beach", isPrivate = false))
        val city = tagDao.insert(TagEntity(name = "City", isPrivate = false))
        tagDao.assign(listOf(1, 2, 3), listOf(beach, city))

        tagDao.remove(listOf(2, 3), listOf(beach))

        assertEquals(
            mapOf(beach to 1, city to 2),
            tagDao.counts(listOf(1, 2)).first().associate { it.tagId to it.count },
        )
    }

    @Test
    fun `deleting a picture or a tag removes its assignments`() = runTest {
        mediaDao.upsert(listOf(mediaEntity(1), mediaEntity(2)))
        val beach = tagDao.insert(TagEntity(name = "Beach", isPrivate = false))
        tagDao.assign(listOf(1, 2), listOf(beach))

        mediaDao.delete(listOf(1))
        assertTrue(tagDao.tagsOf(1, includeRegular = true, includePrivate = true).first().isEmpty())
        assertEquals(
            listOf(beach),
            tagDao.tagsOf(2, includeRegular = true, includePrivate = true).first().map { it.id },
        )

        assertEquals(1, tagDao.delete(beach))
        assertTrue(tagDao.counts(listOf(2)).first().isEmpty())
    }

    @Test
    fun `the built-in tag can't be renamed or deleted`() = runTest {
        assertEquals(0, tagDao.rename(Tag.PRIVATE_ID, "Secret"))
        assertEquals(0, tagDao.delete(Tag.PRIVATE_ID))
        assertEquals(1, tagDao.tags(includeRegular = false, includePrivate = true).first().size)
    }

    @Test
    fun `a picture re-indexed under a reused ID loses the old picture's tags`() = runTest {
        mediaDao.upsert(listOf(mediaEntity(1)))
        val beach = tagDao.insert(TagEntity(name = "Beach", isPrivate = false))
        tagDao.assign(listOf(1), listOf(beach))

        mediaDao.store(listOf(mediaEntity(1, size = 2_000)), verify = true)

        assertTrue(tagDao.tagsOf(1, includeRegular = true, includePrivate = true).first().isEmpty())
    }
}
