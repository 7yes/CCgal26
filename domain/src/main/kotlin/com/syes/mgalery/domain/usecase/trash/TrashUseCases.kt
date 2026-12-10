package com.syes.mgalery.domain.usecase.trash

import androidx.paging.PagingData
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.domain.repository.TrashRepository
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow

class ObservePagedTrash @Inject constructor(private val repository: TrashRepository) {
    operator fun invoke(): Flow<PagingData<MediaItem>> = repository.pagedTrash()
}

class ObserveTrashCount @Inject constructor(private val repository: TrashRepository) {
    operator fun invoke(): Flow<Int> = repository.trashCount()
}

class RequestMoveToTrash @Inject constructor(private val repository: TrashRepository) {
    suspend operator fun invoke(mediaIds: Collection<Long>): ConsentRequest? =
        if (mediaIds.isEmpty()) null else repository.requestTrash(mediaIds.toList())
}

class RequestRestore @Inject constructor(private val repository: TrashRepository) {
    suspend operator fun invoke(mediaIds: Collection<Long>): ConsentRequest? =
        if (mediaIds.isEmpty()) null else repository.requestRestore(mediaIds.toList())
}

class RequestRestoreAll @Inject constructor(private val repository: TrashRepository) {
    suspend operator fun invoke(): ConsentRequest? = repository.requestRestoreAll()
}

class RequestDeleteForever @Inject constructor(private val repository: TrashRepository) {
    suspend operator fun invoke(mediaIds: Collection<Long>): ConsentRequest? =
        if (mediaIds.isEmpty()) null else repository.requestDelete(mediaIds.toList())
}

class RequestEmptyTrash @Inject constructor(private val repository: TrashRepository) {
    suspend operator fun invoke(): ConsentRequest? = repository.requestEmptyTrash()
}

class RequestAutoEmpty @Inject constructor(private val repository: TrashRepository) {
    suspend operator fun invoke(): ConsentRequest? = repository.requestAutoEmpty()
}

class CompleteConsent @Inject constructor(private val repository: TrashRepository) {
    suspend operator fun invoke(request: ConsentRequest, granted: Boolean) =
        repository.complete(request, granted)
}
