package com.syes.mgalery.domain.repository

import androidx.paging.PagingData
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.model.MediaItem
import kotlinx.coroutines.flow.Flow

/**
 * The Recycle bin (MediaStore trash). Every change goes through a [ConsentRequest]: never direct
 * resolver writes (spec §5.4). The `request*` functions return null when no picture qualifies or
 * MediaStore refused to build the request (logged): either way there is nothing to launch.
 */
interface TrashRepository {
    /** Pictures in the bin visible with [revealed], most recently trashed first. */
    fun pagedTrash(revealed: Set<Long> = emptySet()): Flow<PagingData<MediaItem>>

    fun trashCount(revealed: Set<Long> = emptySet()): Flow<Int>

    /** Moves visible pictures to the bin. */
    suspend fun requestTrash(mediaIds: List<Long>): ConsentRequest?

    suspend fun requestRestore(mediaIds: List<Long>): ConsentRequest?

    /** Restores everything the bin shows ([revealed] as in [pagedTrash]). */
    suspend fun requestRestoreAll(revealed: Set<Long> = emptySet()): ConsentRequest?

    /** Permanently deletes pictures that are in the bin. */
    suspend fun requestDelete(mediaIds: List<Long>): ConsentRequest?

    /** Permanently deletes everything the bin shows, whoever trashed it. */
    suspend fun requestEmptyTrash(revealed: Set<Long> = emptySet()): ConsentRequest?

    /** Permanently deletes only what Veil trashed, after re-checking it against MediaStore. */
    suspend fun requestAutoEmpty(): ConsentRequest?

    /** Records the outcome; on approval re-reads the pictures and updates the trash log. Never throws (except cancellation). */
    suspend fun complete(request: ConsentRequest, granted: Boolean)
}
