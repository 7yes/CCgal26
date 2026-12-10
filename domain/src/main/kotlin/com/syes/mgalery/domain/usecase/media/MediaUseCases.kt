package com.syes.mgalery.domain.usecase.media

import androidx.paging.PagingData
import com.syes.mgalery.domain.model.Albums
import com.syes.mgalery.domain.model.MediaDetails
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.domain.repository.MediaRepository
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow

class ObservePagedMedia @Inject constructor(private val repository: MediaRepository) {
    operator fun invoke(filter: MediaFilter, startAt: Int = 0): Flow<PagingData<MediaItem>> =
        repository.pagedMedia(filter, startAt)
}

class ObserveAlbums @Inject constructor(private val repository: MediaRepository) {
    operator fun invoke(): Flow<Albums> = repository.albums()
}

class GetMediaPosition @Inject constructor(private val repository: MediaRepository) {
    suspend operator fun invoke(filter: MediaFilter, mediaId: Long): Int? =
        repository.positionOf(filter, mediaId)
}

class GetMediaDetails @Inject constructor(private val repository: MediaRepository) {
    suspend operator fun invoke(mediaId: Long): MediaDetails? = repository.details(mediaId)
}

class ToggleFavorite @Inject constructor(private val repository: MediaRepository) {
    /** Favorites all of [mediaIds], or un-favorites them when all already are. */
    suspend operator fun invoke(mediaIds: Collection<Long>) {
        if (mediaIds.isNotEmpty()) repository.toggleFavorites(mediaIds.toList())
    }
}

class GetMediaUris @Inject constructor(private val repository: MediaRepository) {
    suspend operator fun invoke(mediaIds: Collection<Long>): List<String> =
        if (mediaIds.isEmpty()) emptyList() else repository.urisOf(mediaIds.toList())
}

class SyncMedia @Inject constructor(private val repository: MediaRepository) {
    suspend operator fun invoke() = repository.sync()
}

class ObserveMediaChanges @Inject constructor(private val repository: MediaRepository) {
    operator fun invoke(): Flow<Unit> = repository.externalChanges()
}
