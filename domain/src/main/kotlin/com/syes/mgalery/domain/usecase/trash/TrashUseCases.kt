package com.syes.mgalery.domain.usecase.trash

import androidx.paging.PagingData
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.domain.repository.TrashRepository
import com.syes.mgalery.domain.usecase.privacy.ObserveRevealedTags
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest

class ObservePagedTrash @Inject constructor(
    private val repository: TrashRepository,
    private val revealedTags: ObserveRevealedTags,
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    operator fun invoke(): Flow<PagingData<MediaItem>> =
        revealedTags().flatMapLatest { repository.pagedTrash(it) }
}

class ObserveTrashCount @Inject constructor(
    private val repository: TrashRepository,
    private val revealedTags: ObserveRevealedTags,
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    operator fun invoke(): Flow<Int> = revealedTags().flatMapLatest { repository.trashCount(it) }
}

class RequestMoveToTrash @Inject constructor(private val repository: TrashRepository) {
    /** MediaStore ids only: a vault id (negative) is never part of a bin request. */
    suspend operator fun invoke(mediaIds: Collection<Long>): ConsentRequest? {
        val ids = mediaIds.filter { it > 0 }
        return if (ids.isEmpty()) null else repository.requestTrash(ids)
    }
}

class RequestRestore @Inject constructor(private val repository: TrashRepository) {
    /** MediaStore ids only: a vault id (negative) is never part of a bin request. */
    suspend operator fun invoke(mediaIds: Collection<Long>): ConsentRequest? {
        val ids = mediaIds.filter { it > 0 }
        return if (ids.isEmpty()) null else repository.requestRestore(ids)
    }
}

class RequestRestoreAll @Inject constructor(
    private val repository: TrashRepository,
    private val revealedTags: ObserveRevealedTags,
) {
    /** Only what the bin shows right now: hidden private pictures stay in the bin. */
    suspend operator fun invoke(): ConsentRequest? =
        repository.requestRestoreAll(revealedTags.current())
}

class RequestDeleteForever @Inject constructor(private val repository: TrashRepository) {
    /** MediaStore ids only: a vault id (negative) is never part of a bin request. */
    suspend operator fun invoke(mediaIds: Collection<Long>): ConsentRequest? {
        val ids = mediaIds.filter { it > 0 }
        return if (ids.isEmpty()) null else repository.requestDelete(ids)
    }
}

class RequestEmptyTrash @Inject constructor(
    private val repository: TrashRepository,
    private val revealedTags: ObserveRevealedTags,
) {
    /** Spec §3.2: deletes every item *shown* in the bin; hidden private pictures stay. */
    suspend operator fun invoke(): ConsentRequest? =
        repository.requestEmptyTrash(revealedTags.current())
}

class RequestAutoEmpty @Inject constructor(private val repository: TrashRepository) {
    suspend operator fun invoke(): ConsentRequest? = repository.requestAutoEmpty()
}

class CompleteConsent @Inject constructor(private val repository: TrashRepository) {
    suspend operator fun invoke(request: ConsentRequest, granted: Boolean) =
        repository.complete(request, granted)
}
