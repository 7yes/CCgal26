package com.syes.mgalery.domain.repository

import androidx.paging.PagingData
import com.syes.mgalery.domain.model.Albums
import com.syes.mgalery.domain.model.MediaDetails
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.domain.model.MediaTypeFilter
import com.syes.mgalery.domain.model.ShareItem
import kotlinx.coroutines.flow.Flow

/**
 * `revealed` is the effective revealed set (spec §3.4): pictures with a private tag outside it are
 * hidden. The default reveals nothing.
 */
interface MediaRepository {
    /**
     * Visible pictures for [filter], newest first; the first page is loaded around index [startAt].
     * [MediaFilter.Private] is inclusive and ignores [revealed] (spec §3.5). [type] narrows the
     * result to pictures or videos.
     */
    fun pagedMedia(
        filter: MediaFilter,
        revealed: Set<Long> = emptySet(),
        startAt: Int = 0,
        type: MediaTypeFilter = MediaTypeFilter.All,
    ): Flow<PagingData<MediaItem>>

    /** Counts and covers use visible pictures only. */
    fun albums(revealed: Set<Long> = emptySet()): Flow<Albums>

    /** Index of [mediaId] in [filter]'s order (narrowed by [type]), or null when it is no longer visible there. */
    suspend fun positionOf(
        filter: MediaFilter,
        mediaId: Long,
        revealed: Set<Long> = emptySet(),
        type: MediaTypeFilter = MediaTypeFilter.All,
    ): Int?

    suspend fun details(mediaId: Long): MediaDetails?

    /** Favorites every picture in [mediaIds], or un-favorites them all when every one already is (atomic). */
    suspend fun toggleFavorites(mediaIds: List<Long>)

    /** Content URI and MIME type of the visible items among [mediaIds], newest first (for sharing). */
    suspend fun shareItemsOf(
        mediaIds: List<Long>,
        revealed: Set<Long> = emptySet(),
    ): List<ShareItem>

    /**
     * Veil Keys' variant of [shareItemsOf] (its browse is inclusive, spec 3.5): content URI and MIME
     * type of the items among [mediaIds] that carry a private tag or live in the vault, whatever
     * is revealed. Binned and unavailable items are left out; nothing else is.
     */
    suspend fun privateShareItemsOf(mediaIds: List<Long>): List<ShareItem>

    /** The pictures among [mediaIds] the gallery shows with [revealed] (not binned, not hidden). */
    suspend fun visibleIds(mediaIds: List<Long>, revealed: Set<Long> = emptySet()): Set<Long>

    /** Mirrors MediaStore into the local index. Never throws (except cancellation); failures keep the last good index. */
    suspend fun sync()

    /** Emits whenever MediaStore reports an image change. */
    fun externalChanges(): Flow<Unit>
}
