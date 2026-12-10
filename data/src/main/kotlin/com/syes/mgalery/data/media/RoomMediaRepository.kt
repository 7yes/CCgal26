package com.syes.mgalery.data.media

import android.util.Log
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.PagingSource
import androidx.paging.map
import com.syes.mgalery.data.db.MediaDao
import com.syes.mgalery.data.db.MediaWithFavorite
import com.syes.mgalery.data.sync.MediaStoreSource
import com.syes.mgalery.data.sync.MediaSyncer
import com.syes.mgalery.domain.model.Album
import com.syes.mgalery.domain.model.Albums
import com.syes.mgalery.domain.model.MediaDetails
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.domain.repository.MediaRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

@Singleton
class RoomMediaRepository @Inject constructor(
    private val dao: MediaDao,
    private val syncer: MediaSyncer,
    private val source: MediaStoreSource,
    private val detailsReader: MediaDetailsReader,
) : MediaRepository {

    override fun pagedMedia(filter: MediaFilter, startAt: Int): Flow<PagingData<MediaItem>> = Pager(
        config = PagingConfig(
            pageSize = PAGE_SIZE,
            enablePlaceholders = true,
            jumpThreshold = PAGE_SIZE * 3,
        ),
        initialKey = startAt,
        pagingSourceFactory = { pagingSource(filter) },
    ).flow.map { page -> page.map { it.toDomain() } }

    override fun albums(): Flow<Albums> = combine(
        dao.collection(favoritesOnly = false),
        dao.collection(favoritesOnly = true),
        dao.folders(),
    ) { all, favorites, folders ->
        Albums(
            all = Album(MediaFilter.All, name = null, coverUri = all.coverUri, count = all.count),
            favorites = Album(
                MediaFilter.Favorites,
                name = null,
                coverUri = favorites.coverUri,
                count = favorites.count,
            ),
            folders = folders.map {
                Album(MediaFilter.Folder(it.bucketId), it.bucketName, it.coverUri, it.count)
            },
        )
    }.distinctUntilChanged()

    override suspend fun positionOf(filter: MediaFilter, mediaId: Long): Int? {
        val item = dao.get(mediaId)?.takeIf { !it.isTrashed && it.isAvailable } ?: return null
        if (filter is MediaFilter.Tagged) {
            val tagIds = filter.tagIds.toList()
            if (tagIds.isEmpty() || !dao.matchesTags(mediaId, tagIds, tagIds.size)) return null
            return dao.countBeforeTagged(tagIds, tagIds.size, item.sortKey, item.id)
        }
        val query = filter.toQuery()
        if (query.bucketId != null && item.bucketId != query.bucketId) return null
        if (query.favoritesOnly && !dao.isFavorite(mediaId)) return null
        return dao.countBefore(query.bucketId, query.favoritesOnly, item.sortKey, item.id)
    }

    override suspend fun details(mediaId: Long): MediaDetails? {
        val entity = dao.get(mediaId) ?: return null
        return withContext(Dispatchers.IO) { detailsReader.read(entity) }
    }

    override suspend fun toggleFavorites(mediaIds: List<Long>) {
        if (mediaIds.isNotEmpty()) dao.toggleFavorites(mediaIds, System.currentTimeMillis())
    }

    // One query keeps the newest-first order; selections stay far below SQLite's 32,766-parameter
    // limit (API 35+), as in toggleFavorites.
    override suspend fun urisOf(mediaIds: List<Long>): List<String> = dao.visibleUris(mediaIds)

    override suspend fun sync() {
        try {
            syncer.sync()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Media sync failed; keeping the last good index", e)
        }
    }

    override fun externalChanges(): Flow<Unit> = source.changes()

    // A tag search passes its distinct IDs and their count (the AND rule's HAVING clause).
    private fun pagingSource(filter: MediaFilter): PagingSource<Int, MediaWithFavorite> =
        when (filter) {
            is MediaFilter.Tagged -> filter.tagIds.toList().let { dao.pagedTagged(it, it.size) }
            else -> filter.toQuery().let { dao.paged(it.bucketId, it.favoritesOnly) }
        }

    private data class Query(val bucketId: Long?, val favoritesOnly: Boolean)

    /** Album filters only: tag searches have their own queries. */
    private fun MediaFilter.toQuery(): Query = when (this) {
        MediaFilter.All -> Query(bucketId = null, favoritesOnly = false)
        MediaFilter.Favorites -> Query(bucketId = null, favoritesOnly = true)
        is MediaFilter.Folder -> Query(bucketId = bucketId, favoritesOnly = false)
        is MediaFilter.Tagged -> throw IllegalArgumentException("Tag searches use pagedTagged")
    }

    private companion object {
        const val TAG = "RoomMediaRepository"

        /** Divisible by every column count (2–6) so pages end on full rows. */
        const val PAGE_SIZE = 60
    }
}
