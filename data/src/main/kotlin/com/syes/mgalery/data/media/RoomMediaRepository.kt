package com.syes.mgalery.data.media

import android.util.Log
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.PagingSource
import androidx.paging.map
import com.syes.mgalery.data.db.MediaDao
import com.syes.mgalery.data.db.MediaWithFavorite
import com.syes.mgalery.data.db.toColumn
import com.syes.mgalery.data.sync.MediaStoreSource
import com.syes.mgalery.data.sync.MediaSyncer
import com.syes.mgalery.data.vault.VaultAccessException
import com.syes.mgalery.data.vault.VaultContentReader
import com.syes.mgalery.data.vault.VaultKeyException
import com.syes.mgalery.domain.model.Album
import com.syes.mgalery.domain.model.Albums
import com.syes.mgalery.domain.model.MediaDetails
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.domain.model.MediaTypeFilter
import com.syes.mgalery.domain.model.ShareItem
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
    private val vaultReader: VaultContentReader,
) : MediaRepository {

    override fun pagedMedia(
        filter: MediaFilter,
        revealed: Set<Long>,
        startAt: Int,
        type: MediaTypeFilter,
    ): Flow<PagingData<MediaItem>> = Pager(
        config = PagingConfig(
            pageSize = PAGE_SIZE,
            enablePlaceholders = true,
            jumpThreshold = PAGE_SIZE * 3,
        ),
        initialKey = startAt,
        pagingSourceFactory = { pagingSource(filter, revealed.toList(), type.toColumn()) },
    ).flow.map { page -> page.map { it.toDomain() } }

    override fun albums(revealed: Set<Long>): Flow<Albums> {
        val ids = revealed.toList()
        return combine(
            dao.collection(favoritesOnly = false, revealedIds = ids),
            dao.collection(favoritesOnly = true, revealedIds = ids),
            dao.folders(ids),
        ) { all, favorites, folders ->
            Albums(
                all = Album(
                    MediaFilter.All,
                    name = null,
                    coverUri = all.coverUri,
                    count = all.count,
                ),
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
    }

    override suspend fun positionOf(
        filter: MediaFilter,
        mediaId: Long,
        revealed: Set<Long>,
        type: MediaTypeFilter,
    ): Int? {
        val item = dao.get(mediaId)?.takeIf { !it.isTrashed && it.isAvailable } ?: return null
        val ids = revealed.toList()
        val mediaType = type.toColumn()
        return when (filter) {
            // Veil Keys browses inclusively: the strict rule doesn't apply.
            is MediaFilter.Private ->
                if (dao.matchesPrivate(mediaId, filter.tagId, mediaType)) {
                    dao.countBeforePrivate(filter.tagId, item.sortKey, item.id, mediaType)
                } else {
                    null
                }

            is MediaFilter.Tagged -> {
                val tagIds = filter.tagIds.toList()
                if (tagIds.isEmpty() ||
                    !dao.matchesTags(mediaId, tagIds, tagIds.size, ids, mediaType)
                ) {
                    null
                } else {
                    dao.countBeforeTagged(
                        tagIds,
                        tagIds.size,
                        item.sortKey,
                        item.id,
                        ids,
                        mediaType,
                    )
                }
            }

            else -> {
                val query = filter.toQuery()
                when {
                    !dao.isVisible(mediaId, ids, mediaType) -> null

                    query.bucketId != null && item.bucketId != query.bucketId -> null

                    query.favoritesOnly && !dao.isFavorite(mediaId) -> null

                    else -> dao.countBefore(
                        query.bucketId,
                        query.favoritesOnly,
                        item.sortKey,
                        item.id,
                        ids,
                        mediaType,
                    )
                }
            }
        }
    }

    override suspend fun details(mediaId: Long): MediaDetails? {
        val entity = dao.get(mediaId) ?: return null
        if (entity.isVault || mediaId < 0) return vaultDetails(mediaId)
        return withContext(Dispatchers.IO) { detailsReader.read(entity) }
    }

    /**
     * A vault item has no MediaStore uri: its details come from the encrypted blob. A closed gate,
     * a missing item, a corrupt blob or missing keys all read as "not available" (null); nothing
     * about the item is logged.
     */
    private suspend fun vaultDetails(vaultId: Long): MediaDetails? = try {
        vaultReader.details(vaultId)
    } catch (_: VaultAccessException) {
        null
    } catch (_: VaultKeyException) {
        null
    }

    override suspend fun toggleFavorites(mediaIds: List<Long>) {
        if (mediaIds.isNotEmpty()) dao.toggleFavorites(mediaIds, System.currentTimeMillis())
    }

    // One query keeps the newest-first order; selections stay far below SQLite's 32,766-parameter
    // limit (API 35+), as in toggleFavorites.
    override suspend fun shareItemsOf(mediaIds: List<Long>, revealed: Set<Long>): List<ShareItem> =
        dao.visibleShareRows(mediaIds, revealed.toList()).map { ShareItem(it.uri, it.mimeType) }

    override suspend fun privateShareItemsOf(mediaIds: List<Long>): List<ShareItem> =
        if (mediaIds.isEmpty()) {
            emptyList()
        } else {
            dao.privateShareRows(mediaIds).map { ShareItem(it.uri, it.mimeType) }
        }

    // Same parameter bound as shareItemsOf.
    override suspend fun visibleIds(mediaIds: List<Long>, revealed: Set<Long>): Set<Long> =
        if (mediaIds.isEmpty()) emptySet() else dao.visibleIds(mediaIds, revealed.toList()).toSet()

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
    private fun pagingSource(
        filter: MediaFilter,
        revealedIds: List<Long>,
        mediaType: Int?,
    ): PagingSource<Int, MediaWithFavorite> = when (filter) {
        is MediaFilter.Private -> dao.pagedPrivate(filter.tagId, mediaType)

        is MediaFilter.Tagged ->
            filter.tagIds.toList().let { dao.pagedTagged(it, it.size, revealedIds, mediaType) }

        else -> filter.toQuery().let {
            dao.paged(it.bucketId, it.favoritesOnly, revealedIds, mediaType)
        }
    }

    private data class Query(val bucketId: Long?, val favoritesOnly: Boolean)

    /** Album filters only: tag searches and private browsing have their own queries. */
    private fun MediaFilter.toQuery(): Query = when (this) {
        MediaFilter.All -> Query(bucketId = null, favoritesOnly = false)
        MediaFilter.Favorites -> Query(bucketId = null, favoritesOnly = true)
        is MediaFilter.Folder -> Query(bucketId = bucketId, favoritesOnly = false)
        is MediaFilter.Tagged -> throw IllegalArgumentException("Tag searches use pagedTagged")
        is MediaFilter.Private -> throw IllegalArgumentException("Use pagedPrivate")
    }

    private companion object {
        const val TAG = "RoomMediaRepository"

        /** Divisible by every column count (2–6) so pages end on full rows. */
        const val PAGE_SIZE = 60
    }
}
