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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MediaDaoTest {

    private lateinit var db: VeilDatabase
    private lateinit var dao: MediaDao

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        dao = db.mediaDao()
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `paged hides trashed and unavailable rows, newest first`() = runTest {
        dao.upsert(
            listOf(
                mediaEntity(1, sortKey = 100),
                mediaEntity(2, sortKey = 300),
                mediaEntity(3, sortKey = 200, isTrashed = true),
                mediaEntity(4, sortKey = 400, isAvailable = false),
            ),
        )
        assertEquals(listOf(2L, 1L), dao.pageIds())
    }

    @Test
    fun `folder and favorites filters`() = runTest {
        dao.upsert(
            listOf(
                mediaEntity(1, bucketId = 10),
                mediaEntity(2, bucketId = 20),
                mediaEntity(3, bucketId = 10),
            ),
        )
        dao.addFavorite(FavoriteEntity(mediaId = 2, addedAt = 0))

        assertEquals(listOf(3L, 1L), dao.pageIds(bucketId = 10))
        assertEquals(listOf(2L), dao.pageIds(favoritesOnly = true))
    }

    @Test
    fun `countBefore matches the paged order including ties`() = runTest {
        dao.upsert(
            listOf(
                mediaEntity(1, sortKey = 500),
                mediaEntity(2, sortKey = 500),
                mediaEntity(3, sortKey = 900),
            ),
        )
        val order = dao.pageIds()

        assertEquals(listOf(3L, 2L, 1L), order)
        order.forEachIndexed { index, id ->
            val row = checkNotNull(dao.get(id))
            assertEquals(
                index,
                dao.countBefore(
                    bucketId = null,
                    favoritesOnly = false,
                    sortKey = row.sortKey,
                    id = row.id,
                    revealedIds = emptyList(),
                ),
            )
        }
    }

    @Test
    fun `folders count visible photos and use the newest as cover`() = runTest {
        dao.upsert(
            listOf(
                mediaEntity(1, sortKey = 100, bucketId = 10, bucketName = "Camera"),
                mediaEntity(2, sortKey = 300, bucketId = 10, bucketName = "Camera"),
                mediaEntity(
                    3,
                    sortKey = 900,
                    bucketId = 10,
                    bucketName = "Camera",
                    isTrashed = true,
                ),
                mediaEntity(4, sortKey = 200, bucketId = 20, bucketName = "WhatsApp"),
            ),
        )
        val folders = dao.folders(emptyList()).first()

        assertEquals(listOf(10L, 20L), folders.map { it.bucketId })
        assertEquals(2, folders[0].count)
        assertEquals(mediaEntity(2).uri, folders[0].coverUri)
    }

    @Test
    fun `collection summary counts all and favorites`() = runTest {
        dao.upsert(listOf(mediaEntity(1, sortKey = 100), mediaEntity(2, sortKey = 200)))
        dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))

        assertEquals(
            CollectionRow(count = 2, coverUri = mediaEntity(2).uri, latest = 200),
            dao.collection(favoritesOnly = false, revealedIds = emptyList()).first(),
        )
        assertEquals(
            CollectionRow(count = 1, coverUri = mediaEntity(1).uri, latest = 100),
            dao.collection(favoritesOnly = true, revealedIds = emptyList()).first(),
        )
    }

    @Test
    fun `upsert keeps favorites and delete cascades to them`() = runTest {
        dao.upsert(listOf(mediaEntity(1)))
        dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))

        dao.upsert(listOf(mediaEntity(1).copy(name = "renamed.jpg")))
        assertTrue(dao.isFavorite(1))

        dao.delete(listOf(1))
        assertFalse(dao.isFavorite(1))
    }

    @Test
    fun `toggleFavorites favorites all unless all already are`() = runTest {
        dao.upsert(listOf(mediaEntity(1), mediaEntity(2)))
        dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))

        dao.toggleFavorites(listOf(1, 2), now = 5)
        assertTrue(dao.isFavorite(1))
        assertTrue(dao.isFavorite(2))

        dao.toggleFavorites(listOf(1, 2), now = 6)
        assertFalse(dao.isFavorite(1))
        assertFalse(dao.isFavorite(2))
    }

    @Test
    fun `toggleFavorites ignores pictures that left the index`() = runTest {
        dao.upsert(listOf(mediaEntity(1)))

        dao.toggleFavorites(listOf(1, 99), now = 5)

        assertTrue(dao.isFavorite(1))
        assertFalse(dao.isFavorite(99))
    }

    @Test
    fun `visibleShareRows skips trashed and unavailable items, newest first`() = runTest {
        dao.upsert(
            listOf(
                mediaEntity(1, sortKey = 100),
                mediaEntity(2, sortKey = 200),
                mediaEntity(3, isTrashed = true),
                mediaEntity(4, isAvailable = false),
            ),
        )

        assertEquals(
            listOf(mediaEntity(2).uri, mediaEntity(1).uri),
            dao.visibleShareRows(listOf(1, 2, 3, 4), emptyList()).map { it.uri },
        )
    }

    @Test
    fun `visibleShareRows carries each row's mime type`() = runTest {
        dao.upsert(
            listOf(
                mediaEntity(1, sortKey = 100),
                mediaEntity(2, sortKey = 200, mimeType = "video/mp4"),
            ),
        )

        assertEquals(
            listOf("video/mp4", "image/jpeg"),
            dao.visibleShareRows(listOf(1, 2), emptyList()).map { it.mimeType },
        )
    }

    @Test
    fun `store replaces a reused ID with another fingerprint and drops its favorite`() = runTest {
        dao.upsert(listOf(mediaEntity(1)))
        dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))

        dao.store(listOf(mediaEntity(1, size = 2_000)), verify = true)

        assertFalse(dao.isFavorite(1))
        assertEquals(mediaFingerprint(2_000, 4_000, 3_000), dao.get(1)?.fingerprint)
    }

    @Test
    fun `store keeps the app data of the same picture`() = runTest {
        dao.upsert(listOf(mediaEntity(1)))
        dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))

        dao.store(
            listOf(mediaEntity(1, isTrashed = true).copy(name = "renamed.jpg")),
            verify = true,
        )

        assertTrue(dao.isFavorite(1))
        assertEquals("renamed.jpg", dao.get(1)?.name)
    }

    @Test
    fun `store without verification keeps app data across an edit`() = runTest {
        dao.upsert(listOf(mediaEntity(1)))
        dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))

        dao.store(listOf(mediaEntity(1, size = 2_000)), verify = false)

        assertTrue(dao.isFavorite(1))
        assertEquals(mediaFingerprint(2_000, 4_000, 3_000), dao.get(1)?.fingerprint)
    }

    @Test
    fun `store treats an ID on another volume as another picture`() = runTest {
        dao.upsert(listOf(mediaEntity(1, volumeName = "1234-5678")))
        dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))

        dao.store(listOf(mediaEntity(1)), verify = false)

        assertFalse(dao.isFavorite(1))
        assertEquals("external_primary", dao.get(1)?.volumeName)
    }

    @Test
    fun `store keeps private tags on a reused ID and drops regular ones`() = runTest {
        dao.upsert(listOf(mediaEntity(1)))
        val ana = tag("Ana", isPrivate = true, listOf(1))
        tag("Beach", isPrivate = false, listOf(1))

        dao.store(listOf(mediaEntity(1, size = 2_000)), verify = true)

        assertEquals(listOf(ana), tagIdsOf(1))
    }

    @Test
    fun `a verifying store carries tags to a later row with the same fingerprint`() = runTest {
        dao.upsert(listOf(mediaEntity(1)))
        val ana = tag("Ana", isPrivate = true, listOf(1))

        dao.store(listOf(mediaEntity(1, size = 2_000)), verify = true)
        dao.store(listOf(mediaEntity(5)), verify = true)

        assertEquals(listOf(ana), tagIdsOf(5))
        assertEquals(
            listOf(CarriedTagEntity(PRIMARY, mediaFingerprint(1_000, 4_000, 3_000), ana)),
            dao.carriedTags(),
        )
    }

    @Test
    fun `a verifying store gives a new ID the tags of its indexed twin`() = runTest {
        dao.upsert(listOf(mediaEntity(1)))
        val ana = tag("Ana", isPrivate = true, listOf(1))

        dao.store(listOf(mediaEntity(5)), verify = true)

        assertEquals(listOf(ana), tagIdsOf(5))
    }

    @Test
    fun `only verifying stores inherit, and never for empty files`() = runTest {
        dao.upsert(listOf(mediaEntity(1), mediaEntity(2, size = 0)))
        tag("Ana", isPrivate = true, listOf(1, 2))

        dao.store(listOf(mediaEntity(5)), verify = false)
        dao.store(listOf(mediaEntity(6, size = 0)), verify = true)

        assertEquals(emptyList<Long>(), tagIdsOf(5))
        assertEquals(emptyList<Long>(), tagIdsOf(6))
    }

    @Test
    fun `dropKeepingTags carries every tag, and only regular ones are forgotten`() = runTest {
        dao.upsert(listOf(mediaEntity(1)))
        val ana = tag("Ana", isPrivate = true, listOf(1))
        val beach = tag("Beach", isPrivate = false, listOf(1))

        dao.dropKeepingTags(listOf(1))

        assertEquals(null, dao.get(1))
        assertEquals(listOf(ana, beach), dao.carriedTags().map { it.tagId })
        dao.forgetCarriedRegularTags(PRIMARY)
        assertEquals(listOf(ana), dao.carriedTags().map { it.tagId })
    }

    @Test
    fun `dropKeepingPrivateTags carries only private tags`() = runTest {
        dao.upsert(listOf(mediaEntity(1)))
        val ana = tag("Ana", isPrivate = true, listOf(1))
        tag("Beach", isPrivate = false, listOf(1))

        dao.dropKeepingPrivateTags(listOf(1))

        assertEquals(null, dao.get(1))
        assertEquals(listOf(ana), dao.carriedTags().map { it.tagId })
    }

    @Test
    fun `a normal store inherits carried private tags from any volume, not regular ones`() =
        runTest {
            dao.upsert(listOf(mediaEntity(1, volumeName = "1234-5678")))
            val ana = tag("Ana", isPrivate = true, listOf(1))
            tag("Beach", isPrivate = false, listOf(1))
            dao.dropKeepingTags(listOf(1))

            dao.store(listOf(mediaEntity(5)), verify = false)

            assertEquals(listOf(ana), tagIdsOf(5))
        }

    private suspend fun tag(name: String, isPrivate: Boolean, mediaIds: List<Long>): Long {
        val tagId = db.tagDao().insert(TagEntity(name = name, isPrivate = isPrivate))
        db.tagDao().assign(mediaIds, listOf(tagId))
        return tagId
    }

    private suspend fun tagIdsOf(mediaId: Long): List<Long> =
        db.tagDao().tagsOf(mediaId, includeRegular = true, includePrivate = true).first()
            .map { it.id }

    private suspend fun MediaDao.pageIds(
        bucketId: Long? = null,
        favoritesOnly: Boolean = false,
    ): List<Long> {
        val page = TestPager(
            PagingConfig(pageSize = 50),
            paged(bucketId, favoritesOnly, emptyList()),
        ).refresh()
        return (page as PagingSource.LoadResult.Page).data.map { it.media.id }
    }
}
