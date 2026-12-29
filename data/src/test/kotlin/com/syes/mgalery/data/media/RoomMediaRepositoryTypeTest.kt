package com.syes.mgalery.data.media

import androidx.paging.testing.asSnapshot
import androidx.test.core.app.ApplicationProvider
import com.syes.mgalery.data.db.MEDIA_TYPE_IMAGE
import com.syes.mgalery.data.db.MEDIA_TYPE_VIDEO
import com.syes.mgalery.data.db.TagEntity
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.db.toMediaType
import com.syes.mgalery.data.sync.MediaSyncer
import com.syes.mgalery.data.testing.FakeMediaStoreSource
import com.syes.mgalery.data.testing.InMemorySyncStateStore
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaEntity
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.model.MediaType
import com.syes.mgalery.domain.model.MediaTypeFilter
import com.syes.mgalery.domain.testing.FakeMediaAccessRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The media type filter across every query that lists, positions or counts pictures. */
@RunWith(RobolectricTestRunner::class)
class RoomMediaRepositoryTypeTest {

    private lateinit var db: VeilDatabase
    private lateinit var repository: RoomMediaRepository

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        val source = FakeMediaStoreSource()
        val syncer = MediaSyncer(
            source,
            db.mediaDao(),
            InMemorySyncStateStore(),
            FakeMediaAccessRepository(),
            db.trashDao(),
        )
        repository = RoomMediaRepository(
            db.mediaDao(),
            syncer,
            source,
            MediaDetailsReader(ApplicationProvider.getApplicationContext()),
            FakeVaultContentReader(),
        )
    }

    @After
    fun tearDown() = db.close()

    // 1 and 3 are pictures, 2 and 4 videos; newest first: 4, 3, 2, 1.
    private suspend fun seed() {
        db.mediaDao().upsert(
            listOf(
                mediaEntity(1, sortKey = 100),
                mediaEntity(2, sortKey = 200, mediaType = MEDIA_TYPE_VIDEO, durationMs = 5_000),
                mediaEntity(3, sortKey = 300),
                mediaEntity(4, sortKey = 400, mediaType = MEDIA_TYPE_VIDEO),
            ),
        )
    }

    private suspend fun ids(
        filter: MediaFilter,
        type: MediaTypeFilter,
        revealed: Set<Long> = emptySet(),
    ) = repository.pagedMedia(filter, revealed, type = type).asSnapshot().map { it.id }

    @Test
    fun `the timeline narrows by type`() = runTest {
        seed()

        assertEquals(listOf(4L, 3L, 2L, 1L), ids(MediaFilter.All, MediaTypeFilter.All))
        assertEquals(listOf(3L, 1L), ids(MediaFilter.All, MediaTypeFilter.Photos))
        assertEquals(listOf(4L, 2L), ids(MediaFilter.All, MediaTypeFilter.Videos))
    }

    @Test
    fun `items carry their type and duration`() = runTest {
        seed()

        val items = repository.pagedMedia(MediaFilter.All, emptySet()).asSnapshot()
            .associateBy { it.id }
        assertEquals(MediaType.Image, items.getValue(1).type)
        assertNull(items.getValue(1).durationMs)
        assertEquals(MediaType.Video, items.getValue(2).type)
        assertEquals(5_000L, items.getValue(2).durationMs)
    }

    @Test
    fun `folders and favorites narrow by type too`() = runTest {
        seed()
        db.mediaDao().addFavorites(listOf(1, 2), now = 0)

        assertEquals(listOf(3L, 1L), ids(MediaFilter.Folder(1), MediaTypeFilter.Photos))
        assertEquals(listOf(2L), ids(MediaFilter.Favorites, MediaTypeFilter.Videos))
        assertEquals(listOf(1L), ids(MediaFilter.Favorites, MediaTypeFilter.Photos))
    }

    @Test
    fun `positionOf counts only the chosen type in every branch`() = runTest {
        seed()
        val beach = db.tagDao().insert(TagEntity(name = "Beach", isPrivate = false))
        val ana = db.tagDao().insert(TagEntity(name = "Ana", isPrivate = true))
        db.tagDao().assign(listOf(1, 2, 3, 4), listOf(beach))
        db.tagDao().assign(listOf(1, 2, 3, 4), listOf(ana))
        val filters = listOf(
            MediaFilter.All,
            MediaFilter.Folder(1),
            MediaFilter.Tagged(setOf(beach)),
            MediaFilter.Private(null),
            MediaFilter.Private(ana),
        )

        for (filter in filters) {
            val revealed = setOf(ana)
            assertEquals(0, repository.positionOf(filter, 3, revealed, MediaTypeFilter.Photos))
            assertEquals(1, repository.positionOf(filter, 1, revealed, MediaTypeFilter.Photos))
            assertNull(repository.positionOf(filter, 2, revealed, MediaTypeFilter.Photos))
            assertEquals(0, repository.positionOf(filter, 4, revealed, MediaTypeFilter.Videos))
            assertEquals(1, repository.positionOf(filter, 2, revealed, MediaTypeFilter.Videos))
            assertNull(repository.positionOf(filter, 1, revealed, MediaTypeFilter.Videos))
            assertEquals(2, repository.positionOf(filter, 2, revealed, MediaTypeFilter.All))
        }
    }

    @Test
    fun `tag search and private browse narrow by type`() = runTest {
        seed()
        val beach = db.tagDao().insert(TagEntity(name = "Beach", isPrivate = false))
        val ana = db.tagDao().insert(TagEntity(name = "Ana", isPrivate = true))
        db.tagDao().assign(listOf(1, 2, 3), listOf(beach))
        db.tagDao().assign(listOf(2, 3, 4), listOf(ana))

        val search = MediaFilter.Tagged(setOf(beach))
        val revealed = setOf(ana)
        assertEquals(listOf(3L, 1L), ids(search, MediaTypeFilter.Photos, revealed))
        assertEquals(listOf(2L), ids(search, MediaTypeFilter.Videos, revealed))
        assertEquals(listOf(3L, 2L, 1L), ids(search, MediaTypeFilter.All, revealed))

        // Private browsing is inclusive: no reveal needed.
        assertEquals(listOf(3L), ids(MediaFilter.Private(null), MediaTypeFilter.Photos))
        assertEquals(listOf(4L, 2L), ids(MediaFilter.Private(ana), MediaTypeFilter.Videos))
        assertEquals(listOf(4L, 3L, 2L), ids(MediaFilter.Private(null), MediaTypeFilter.All))
    }

    @Test
    fun `a type filter still respects the private rule`() = runTest {
        seed()
        val ana = db.tagDao().insert(TagEntity(name = "Ana", isPrivate = true))
        db.tagDao().assign(listOf(4), listOf(ana))

        assertEquals(listOf(2L), ids(MediaFilter.All, MediaTypeFilter.Videos))
        assertEquals(listOf(4L, 2L), ids(MediaFilter.All, MediaTypeFilter.Videos, setOf(ana)))
        assertNull(repository.positionOf(MediaFilter.All, 4, emptySet(), MediaTypeFilter.Videos))
    }

    @Test
    fun `the DAO filter agrees with MediaTypeFilter matches`() = runTest {
        seed()
        val all = (1L..4L).map { db.mediaDao().get(it)!! }

        for (filter in MediaTypeFilter.entries) {
            val expected = all.filter { filter.matches(it.mediaType.toMediaType()) }
                .sortedByDescending { it.sortKey }.map { it.id }
            assertEquals(expected, ids(MediaFilter.All, filter))
        }
    }

    @Test
    fun `albums count and cover both pictures and videos`() = runTest {
        seed()
        db.mediaDao().addFavorites(listOf(4), now = 0)

        val albums = repository.albums(emptySet()).first()

        assertEquals(4, albums.all.count)
        assertEquals(4, albums.folders.single().count)
        assertEquals(1, albums.favorites.count)
        assertEquals(mediaEntity(4, mediaType = MEDIA_TYPE_VIDEO).uri, albums.all.coverUri)
    }

    @Test
    fun `rows without a video type are pictures`() = runTest {
        db.mediaDao().upsert(listOf(mediaEntity(1, mediaType = MEDIA_TYPE_IMAGE)))

        assertEquals(MediaType.Image, db.mediaDao().get(1)!!.mediaType.toMediaType())
    }
}
