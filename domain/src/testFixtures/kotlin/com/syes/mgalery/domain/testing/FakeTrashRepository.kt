package com.syes.mgalery.domain.testing

import androidx.paging.PagingData
import com.syes.mgalery.domain.model.ConsentKind
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.domain.repository.TrashRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

data class FakeConsentRequest(override val kind: ConsentKind, override val mediaIds: List<Long>) :
    ConsentRequest

/**
 * In-memory bin. Requests are built for the IDs passed in (null when there are none);
 * [completed] records every outcome. The fake has no private rule (revealed sets are ignored).
 */
class FakeTrashRepository : TrashRepository {
    /** The bin's content, most recently trashed first. */
    val trashed = MutableStateFlow<List<MediaItem>>(emptyList())

    /** IDs Veil trashed itself: the only auto-empty candidates. */
    val trashedByVeil = mutableSetOf<Long>()

    val completed = mutableListOf<Pair<ConsentRequest, Boolean>>()

    /** Runs at the start of [requestAutoEmpty] (e.g. to hold the bin re-read in progress). */
    var onRequestAutoEmpty: suspend () -> Unit = {}

    /** Runs at the start of [complete] (e.g. to hold a completion in progress). */
    var onComplete: suspend () -> Unit = {}

    override fun pagedTrash(revealed: Set<Long>): Flow<PagingData<MediaItem>> =
        trashed.map { PagingData.from(it) }

    override fun trashCount(revealed: Set<Long>): Flow<Int> = trashed.map { it.size }

    override suspend fun requestTrash(mediaIds: List<Long>) = request(ConsentKind.TRASH, mediaIds)

    override suspend fun requestRestore(mediaIds: List<Long>) =
        request(ConsentKind.RESTORE, mediaIds)

    override suspend fun requestRestoreAll(revealed: Set<Long>) =
        request(ConsentKind.RESTORE, binIds())

    override suspend fun requestDelete(mediaIds: List<Long>) = request(ConsentKind.DELETE, mediaIds)

    override suspend fun requestEmptyTrash(revealed: Set<Long>) =
        request(ConsentKind.DELETE, binIds())

    override suspend fun requestAutoEmpty(): ConsentRequest? {
        onRequestAutoEmpty()
        return request(ConsentKind.DELETE, binIds().filter { it in trashedByVeil })
    }

    override suspend fun complete(request: ConsentRequest, granted: Boolean) {
        onComplete()
        completed += request to granted
    }

    private fun binIds(): List<Long> = trashed.value.map { it.id }

    private fun request(kind: ConsentKind, mediaIds: List<Long>): ConsentRequest? =
        if (mediaIds.isEmpty()) null else FakeConsentRequest(kind, mediaIds)
}
