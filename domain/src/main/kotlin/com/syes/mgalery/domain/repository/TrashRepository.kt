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
    /** Pictures in the bin, most recently trashed first. */
    fun pagedTrash(): Flow<PagingData<MediaItem>>

    fun trashCount(): Flow<Int>

    /** Moves visible pictures to the bin. */
    suspend fun requestTrash(mediaIds: List<Long>): ConsentRequest?

    suspend fun requestRestore(mediaIds: List<Long>): ConsentRequest?

    suspend fun requestRestoreAll(): ConsentRequest?

    /** Permanently deletes pictures that are in the bin. */
    suspend fun requestDelete(mediaIds: List<Long>): ConsentRequest?

    /** Permanently deletes everything shown in the bin, whoever trashed it. */
    suspend fun requestEmptyTrash(): ConsentRequest?

    /** Permanently deletes only what Veil trashed, after re-checking it against MediaStore. */
    suspend fun requestAutoEmpty(): ConsentRequest?

    /** Records the outcome; on approval re-reads the pictures and updates the trash log. Never throws (except cancellation). */
    suspend fun complete(request: ConsentRequest, granted: Boolean)
}
