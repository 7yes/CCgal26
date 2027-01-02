package com.syes.mgalery.domain.usecase.media

import androidx.paging.PagingData
import com.syes.mgalery.domain.model.Albums
import com.syes.mgalery.domain.model.MediaDetails
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.domain.model.MediaTypeFilter
import com.syes.mgalery.domain.model.ShareItem
import com.syes.mgalery.domain.repository.MediaRepository
import com.syes.mgalery.domain.usecase.privacy.ObserveRevealedTags
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformLatest

/**
 * Album filters follow the strict rule with the effective revealed set; a lock or unlock hands the
 * screen a new PagingData. [MediaFilter.Private] is Veil Keys' inclusive browse.
 */
class ObservePagedMedia @Inject constructor(
    private val repository: MediaRepository,
    private val revealedTags: ObserveRevealedTags,
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    operator fun invoke(
        filter: MediaFilter,
        startAt: Int = 0,
        type: MediaTypeFilter = MediaTypeFilter.All,
    ): Flow<PagingData<MediaItem>> = if (filter is MediaFilter.Private) {
        repository.pagedMedia(filter, startAt = startAt, type = type)
    } else {
        revealedTags().flatMapLatest { repository.pagedMedia(filter, it, startAt, type) }
    }
}

class ObservePrivateMedia @Inject constructor(private val repository: MediaRepository) {
    /** Every picture with a private tag ([tagId] null) or with [tagId] (spec §3.5). */
    operator fun invoke(tagId: Long?): Flow<PagingData<MediaItem>> =
        repository.pagedMedia(MediaFilter.Private(tagId))
}

class ObserveAlbums @Inject constructor(
    private val repository: MediaRepository,
    private val revealedTags: ObserveRevealedTags,
) {
    /**
     * When the revealed set shrinks (a lock), the albums on hand lose their covers at once, names
     * and counts kept: a cover may be a picture that is now hidden, and the new query takes a
     * moment. Its answer brings the covers back.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    operator fun invoke(): Flow<Albums> = flow {
        var shown: Albums? = null
        var lastRevealed = emptySet<Long>()
        val albums = revealedTags().transformLatest { revealed ->
            val shrank = !revealed.containsAll(lastRevealed)
            lastRevealed = revealed
            if (shrank) shown?.let { emit(it.withoutCovers()) }
            repository.albums(revealed).collect {
                shown = it
                emit(it)
            }
        }
        emitAll(albums)
    }

    private fun Albums.withoutCovers() = Albums(
        all = all.copy(coverUri = null),
        favorites = favorites.copy(coverUri = null),
        folders = folders.map { it.copy(coverUri = null) },
    )
}

class GetMediaPosition @Inject constructor(
    private val repository: MediaRepository,
    private val revealedTags: ObserveRevealedTags,
) {
    suspend operator fun invoke(
        filter: MediaFilter,
        mediaId: Long,
        type: MediaTypeFilter = MediaTypeFilter.All,
    ): Int? = repository.positionOf(filter, mediaId, revealedTags.current(), type)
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

class GetShareItems @Inject constructor(
    private val repository: MediaRepository,
    private val revealedTags: ObserveRevealedTags,
) {
    suspend operator fun invoke(mediaIds: Collection<Long>): List<ShareItem> =
        if (mediaIds.isEmpty()) {
            emptyList()
        } else {
            repository.shareItemsOf(mediaIds.toList(), revealedTags.current())
        }
}

/** What Veil Keys' browser shares: private items (tagged or in the vault), revealed or not. */
class GetPrivateShareItems @Inject constructor(private val repository: MediaRepository) {
    suspend operator fun invoke(mediaIds: Collection<Long>): List<ShareItem> =
        if (mediaIds.isEmpty()) emptyList() else repository.privateShareItemsOf(mediaIds.toList())
}

class FilterVisible @Inject constructor(
    private val repository: MediaRepository,
    private val revealedTags: ObserveRevealedTags,
) {
    /**
     * The pictures among [mediaIds] the gallery shows right now, in the given order: a selection
     * must never act on a picture a lock has just hidden.
     */
    suspend operator fun invoke(mediaIds: Collection<Long>): List<Long> {
        if (mediaIds.isEmpty()) return emptyList()
        val visible = repository.visibleIds(mediaIds.toList(), revealedTags.current())
        return mediaIds.filter { it in visible }
    }
}

class SyncMedia @Inject constructor(private val repository: MediaRepository) {
    suspend operator fun invoke() = repository.sync()
}

class ObserveMediaChanges @Inject constructor(private val repository: MediaRepository) {
    operator fun invoke(): Flow<Unit> = repository.externalChanges()
}
