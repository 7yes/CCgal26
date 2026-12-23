package com.syes.mgalery.domain.usecase.media

import androidx.paging.PagingData
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.domain.model.MediaType
import com.syes.mgalery.domain.model.MediaTypeFilter
import com.syes.mgalery.domain.repository.MediaRepository
import com.syes.mgalery.domain.testing.FakeLockRepository
import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.testing.FakeRevealSelectionRepository
import com.syes.mgalery.domain.testing.FakeTagRepository
import com.syes.mgalery.domain.testing.mediaItem
import com.syes.mgalery.domain.testing.revealedTags
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MediaTypeFilterTest {

    private val media = FakeMediaRepository().apply {
        items.value = listOf(
            mediaItem(4, type = MediaType.Video, durationMs = 5_000, isFavorite = true),
            mediaItem(3),
            mediaItem(2, type = MediaType.Video, durationMs = 1_000),
            mediaItem(1, isFavorite = true),
        )
    }
    private val revealed = revealedTags(
        FakeLockRepository(),
        FakeRevealSelectionRepository(),
        FakeTagRepository(),
    )

    @Test
    fun `a media item is an image with no duration by default`() {
        val item = mediaItem(1)
        assertEquals(MediaType.Image, item.type)
        assertNull(item.durationMs)
    }

    @Test
    fun `a video carries its type and duration`() {
        val item = mediaItem(2, type = MediaType.Video, durationMs = 1_000)
        assertEquals(MediaType.Video, item.type)
        assertEquals(1_000L, item.durationMs)
    }

    @Test
    fun `positions count only the chosen type`() = runTest {
        val position = GetMediaPosition(media, revealed)

        assertEquals(1, position(MediaFilter.All, 3))
        assertEquals(0, position(MediaFilter.All, 3, MediaTypeFilter.Photos))
        assertNull(position(MediaFilter.All, 4, MediaTypeFilter.Photos))
        assertEquals(1, position(MediaFilter.All, 2, MediaTypeFilter.Videos))
        assertNull(position(MediaFilter.All, 1, MediaTypeFilter.Videos))
    }

    @Test
    fun `the type combines with other filters`() = runTest {
        val position = GetMediaPosition(media, revealed)

        assertEquals(0, position(MediaFilter.Favorites, 4, MediaTypeFilter.Videos))
        assertNull(position(MediaFilter.Favorites, 4, MediaTypeFilter.Photos))
        assertEquals(0, position(MediaFilter.Favorites, 1, MediaTypeFilter.Photos))
        assertEquals(0, position(MediaFilter.Folder(1), 4, MediaTypeFilter.All))
    }

    @Test
    fun `the paged use case hands the type to the repository`() = runTest {
        val seen = mutableListOf<MediaTypeFilter>()
        val spy = object : MediaRepository by media {
            override fun pagedMedia(
                filter: MediaFilter,
                revealed: Set<Long>,
                startAt: Int,
                type: MediaTypeFilter,
            ): Flow<PagingData<MediaItem>> {
                seen += type
                return flowOf(PagingData.empty())
            }
        }
        val paged = ObservePagedMedia(spy, revealed)

        paged(MediaFilter.All).first()
        paged(MediaFilter.All, type = MediaTypeFilter.Videos).first()
        paged(MediaFilter.Private(null), type = MediaTypeFilter.Photos).first()

        assertEquals(
            listOf(MediaTypeFilter.All, MediaTypeFilter.Videos, MediaTypeFilter.Photos),
            seen,
        )
    }
}
