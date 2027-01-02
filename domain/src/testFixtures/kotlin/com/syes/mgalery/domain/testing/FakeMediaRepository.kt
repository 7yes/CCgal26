package com.syes.mgalery.domain.testing

import androidx.paging.PagingData
import com.syes.mgalery.domain.model.Album
import com.syes.mgalery.domain.model.Albums
import com.syes.mgalery.domain.model.MediaDetails
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.domain.model.MediaTypeFilter
import com.syes.mgalery.domain.model.ShareItem
import com.syes.mgalery.domain.policy.PrivateBrowserPolicy
import com.syes.mgalery.domain.policy.VisibilityPolicy
import com.syes.mgalery.domain.repository.MediaRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/**
 * In-memory repository; [items] are assumed to be in timeline order already. Applies the strict
 * rule ([VisibilityPolicy]) and the inclusive browse ([PrivateBrowserPolicy]) with [mediaTags]
 * and [privateTagIds]. [albums] ignores the revealed set.
 */
class FakeMediaRepository : MediaRepository {
    val items = MutableStateFlow<List<MediaItem>>(emptyList())
    val albumsState = MutableStateFlow(
        Albums(
            all = Album(MediaFilter.All, name = null, coverUri = null, count = 0),
            favorites = Album(MediaFilter.Favorites, name = null, coverUri = null, count = 0),
            folders = emptyList(),
        ),
    )
    val detailsById = mutableMapOf<Long, MediaDetails>()

    /** Tag IDs per picture: [MediaFilter.Tagged], [MediaFilter.Private] and the private rule. */
    val mediaTags = mutableMapOf<Long, Set<Long>>()

    /** Which tag IDs are private. */
    val privateTagIds = mutableSetOf<Long>()
    val changes = MutableSharedFlow<Unit>()
    var syncCount = 0
        private set

    /** Runs inside [sync] before it counts (e.g. to hold a sync in progress). */
    var onSync: suspend () -> Unit = {}

    override fun pagedMedia(
        filter: MediaFilter,
        revealed: Set<Long>,
        startAt: Int,
        type: MediaTypeFilter,
    ): Flow<PagingData<MediaItem>> =
        items.map { list -> PagingData.from(list.filter { it.shows(filter, revealed, type) }) }

    override fun albums(revealed: Set<Long>): Flow<Albums> = albumsState

    override suspend fun positionOf(
        filter: MediaFilter,
        mediaId: Long,
        revealed: Set<Long>,
        type: MediaTypeFilter,
    ): Int? = items.value.filter { it.shows(filter, revealed, type) }
        .indexOfFirst { it.id == mediaId }
        .takeIf { it >= 0 }

    override suspend fun details(mediaId: Long): MediaDetails? = detailsById[mediaId]

    override suspend fun toggleFavorites(mediaIds: List<Long>) {
        items.update { list ->
            val favorite = list.any { it.id in mediaIds && !it.isFavorite }
            list.map { if (it.id in mediaIds) it.copy(isFavorite = favorite) else it }
        }
    }

    override suspend fun shareItemsOf(mediaIds: List<Long>, revealed: Set<Long>): List<ShareItem> =
        items.value.filter { it.id in mediaIds && it.shows(MediaFilter.All, revealed) }
            .map { ShareItem(it.uri, it.mimeType) }

    override suspend fun privateShareItemsOf(mediaIds: List<Long>): List<ShareItem> =
        items.value.filter { it.id in mediaIds && (it.isVault || it.privateTags().isNotEmpty()) }
            .map { ShareItem(it.uri, it.mimeType) }

    override suspend fun visibleIds(mediaIds: List<Long>, revealed: Set<Long>): Set<Long> =
        items.value.filter { it.id in mediaIds && it.shows(MediaFilter.All, revealed) }
            .mapTo(HashSet()) { it.id }

    override suspend fun sync() {
        onSync()
        syncCount++
    }

    override fun externalChanges(): Flow<Unit> = changes

    private fun MediaItem.privateTags(): Set<Long> =
        mediaTags[id].orEmpty().filterTo(HashSet()) { it in privateTagIds }

    private fun MediaItem.shows(
        filter: MediaFilter,
        revealed: Set<Long>,
        type: MediaTypeFilter = MediaTypeFilter.All,
    ): Boolean {
        if (!type.matches(this.type)) return false
        if (filter is MediaFilter.Private) {
            return PrivateBrowserPolicy.matches(privateTags(), filter.tagId)
        }
        if (!VisibilityPolicy.isVisible(privateTags(), revealed)) return false
        return when (filter) {
            MediaFilter.All -> true

            MediaFilter.Favorites -> isFavorite

            is MediaFilter.Folder -> bucketId == filter.bucketId

            is MediaFilter.Tagged ->
                filter.tagIds.isNotEmpty() && mediaTags[id].orEmpty().containsAll(filter.tagIds)

            is MediaFilter.Private -> true
        }
    }
}
