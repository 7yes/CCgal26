package com.syes.mgalery.domain.repository

import androidx.paging.PagingData
import com.syes.mgalery.domain.model.Albums
import com.syes.mgalery.domain.model.MediaDetails
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.model.MediaItem
import kotlinx.coroutines.flow.Flow

interface MediaRepository {
    /** Visible pictures for [filter], newest first; the first page is loaded around index [startAt]. */
    fun pagedMedia(filter: MediaFilter, startAt: Int = 0): Flow<PagingData<MediaItem>>

    fun albums(): Flow<Albums>

    /** Index of [mediaId] in [filter]'s order, or null when it is no longer visible there. */
    suspend fun positionOf(filter: MediaFilter, mediaId: Long): Int?

    suspend fun details(mediaId: Long): MediaDetails?

    /** Favorites every picture in [mediaIds], or un-favorites them all when every one already is (atomic). */
    suspend fun toggleFavorites(mediaIds: List<Long>)

    /** Content URIs of the visible pictures among [mediaIds], newest first (for sharing). */
    suspend fun urisOf(mediaIds: List<Long>): List<String>

    /** Mirrors MediaStore into the local index. Never throws (except cancellation); failures keep the last good index. */
    suspend fun sync()

    /** Emits whenever MediaStore reports an image change. */
    fun externalChanges(): Flow<Unit>
}
