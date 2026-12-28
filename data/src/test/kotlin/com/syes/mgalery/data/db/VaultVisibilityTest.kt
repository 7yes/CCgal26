package com.syes.mgalery.data.db

import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaEntity
import com.syes.mgalery.data.testing.vaultItemEntity
import com.syes.mgalery.data.testing.vaultMediaEntity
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

/** An original whose encrypted copy exists is hidden everywhere; the vault row itself is shown. */
@RunWith(RobolectricTestRunner::class)
class VaultVisibilityTest {

    private lateinit var db: VeilDatabase

    private val media get() = db.mediaDao()
    private val vault get() = db.vaultDao()

    @Before
    fun setUp() {
        db = inMemoryDatabase()
    }

    @After
    fun tearDown() = db.close()

    /** Original 10 (older, bucket 1) and plain photo 11; vault copy -1 of 10, in the same bucket. */
    private suspend fun seed(state: VaultItemState, originalMediaId: Long? = 10) {
        media.upsert(
            listOf(mediaEntity(10, sortKey = 10_000), mediaEntity(11, sortKey = 11_000)),
        )
        media.upsert(listOf(vaultMediaEntity(-1, sortKey = 12_000)))
        vault.insertItem(vaultItemEntity(-1, state, originalMediaId))
    }

    private suspend fun visible() = media.visibleIds(listOf(10, 11, -1), emptyList()).toSet()

    @Test
    fun `ENCRYPTED hides the original and shows the vault row`() = runTest {
        seed(VaultItemState.ENCRYPTED)

        assertEquals(setOf(11L, -1L), visible())
        assertFalse(media.isVisible(10, emptyList()))
        assertTrue(media.isVisible(-1, emptyList()))
        assertEquals(
            listOf(-1L, 11L),
            media.visibleShareRows(listOf(10, 11, -1), emptyList()).map {
                it.uri.substringAfterLast('/').toLong()
            },
        )
    }

    @Test
    fun `ENCRYPTED original is out of albums, collection and counts`() = runTest {
        seed(VaultItemState.ENCRYPTED)

        val folder = media.folders(emptyList()).first().single()
        assertEquals(2, folder.count)
        assertEquals(12_000L, folder.latest)
        assertEquals(
            2,
            media.collection(favoritesOnly = false, revealedIds = emptyList()).first().count,
        )
        // Items before the oldest shown photo (11): only the vault row.
        assertEquals(
            1,
            media.countBefore(null, false, sortKey = 11_000, id = 11, revealedIds = emptyList()),
        )
    }

    @Test
    fun `ENCRYPTED original is out of tag counts and tag search`() = runTest {
        seed(VaultItemState.ENCRYPTED)
        val beach = db.tagDao().insert(TagEntity(name = "Beach", isPrivate = false))
        db.tagDao().assign(listOf(10, 11, -1), listOf(beach))

        val regular = db.tagDao().tagsWithCounts(true, true, emptyList()).first()
        assertEquals(2, regular.single { it.tag.id == beach }.count)
        assertFalse(media.matchesTags(10, listOf(beach), 1, emptyList()))
        assertTrue(media.matchesTags(-1, listOf(beach), 1, emptyList()))

        // The inclusive private browse counts and matches the same way.
        db.tagDao().assign(listOf(10, 11, -1), listOf(1))
        assertEquals(2, db.tagDao().privateTagsWithCounts().first().single().count)
        assertFalse(media.matchesPrivate(10, null))
        assertTrue(media.matchesPrivate(-1, null))
    }

    @Test
    fun `SECURED shows an unrelated photo that reuses the old id`() = runTest {
        seed(VaultItemState.ENCRYPTED)
        vault.clearOriginal(-1)

        assertEquals(setOf(10L, 11L, -1L), visible())
    }

    @Test
    fun `RESTORING does not hide the original`() = runTest {
        seed(VaultItemState.RESTORING)

        assertEquals(setOf(10L, 11L, -1L), visible())
    }
}
