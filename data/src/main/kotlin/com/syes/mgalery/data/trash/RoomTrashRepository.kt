package com.syes.mgalery.data.trash

import android.util.Log
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.map
import com.syes.mgalery.data.db.MediaUri
import com.syes.mgalery.data.db.TrashDao
import com.syes.mgalery.data.media.toDomain
import com.syes.mgalery.data.sync.MediaSyncer
import com.syes.mgalery.domain.model.ConsentKind
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.domain.repository.TrashRepository
import java.time.Clock
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

@Singleton
class RoomTrashRepository @Inject constructor(
    private val trashDao: TrashDao,
    private val syncer: MediaSyncer,
    private val requests: ConsentRequestFactory,
    private val clock: Clock,
) : TrashRepository {

    override fun pagedTrash(revealed: Set<Long>): Flow<PagingData<MediaItem>> = Pager(
        config = PagingConfig(pageSize = PAGE_SIZE, enablePlaceholders = true),
        pagingSourceFactory = { trashDao.paged(revealed.toList()) },
    ).flow.map { page -> page.map { it.toDomain() } }

    override fun trashCount(revealed: Set<Long>): Flow<Int> =
        trashDao.count(revealed.toList()).distinctUntilChanged()

    override suspend fun requestTrash(mediaIds: List<Long>): ConsentRequest? =
        request(ConsentKind.TRASH, mediaIds.lookup { trashDao.trashable(it) })

    override suspend fun requestRestore(mediaIds: List<Long>): ConsentRequest? =
        request(ConsentKind.RESTORE, mediaIds.lookup { trashDao.inBin(it) })

    override suspend fun requestRestoreAll(revealed: Set<Long>): ConsentRequest? =
        request(ConsentKind.RESTORE, trashDao.allInBin(revealed.toList()))

    override suspend fun requestDelete(mediaIds: List<Long>): ConsentRequest? =
        request(ConsentKind.DELETE, mediaIds.lookup { trashDao.inBin(it) })

    override suspend fun requestEmptyTrash(revealed: Set<Long>): ConsentRequest? =
        request(ConsentKind.DELETE, trashDao.allInBin(revealed.toList()))

    override suspend fun requestAutoEmpty(): ConsentRequest? {
        val logged = trashDao.loggedIds()
        if (logged.isEmpty()) return null
        // The index may be stale (Veil was in the background): a picture restored elsewhere must
        // never be deleted, so re-read every candidate first.
        if (!refresh(logged)) return null
        return request(ConsentKind.DELETE, trashDao.trashedByVeil())
    }

    override suspend fun complete(request: ConsentRequest, granted: Boolean) {
        // The vault's own flow completes these (`VaultOriginals`); never the bin's.
        if (!granted || request.kind == ConsentKind.VAULT_ORIGINALS) return
        // MediaStore already applied it: finish even if the caller leaves (e.g. a cleared
        // ViewModel), and never throw; the next sync reconciles whatever failed here.
        withContext(NonCancellable) {
            try {
                if (!syncer.refresh(request.mediaIds)) return@withContext
                if (request.kind == ConsentKind.TRASH) {
                    val now = clock.millis()
                    request.mediaIds.chunked(SQL_CHUNK).forEach { trashDao.log(it, now) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't record an approved ${request.kind} request", e)
            }
        }
    }

    /** False when MediaStore couldn't be read; the next sync reconciles the index. */
    private suspend fun refresh(ids: List<Long>): Boolean = try {
        syncer.refresh(ids)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Couldn't re-read ${ids.size} pictures from MediaStore", e)
        false
    }

    private suspend fun List<Long>.lookup(
        query: suspend (List<Long>) -> List<MediaUri>,
    ): List<MediaUri> = chunked(SQL_CHUNK).flatMap { query(it) }

    /** Null when there's nothing to do, or when MediaStore refused to build the request. */
    private fun request(kind: ConsentKind, items: List<MediaUri>): ConsentRequest? {
        if (items.isEmpty()) return null
        return try {
            requests.create(kind, items)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A Binder call: it can fail, e.g. when the URI list is too large for one transaction.
            Log.w(TAG, "Couldn't build a $kind request for ${items.size} pictures", e)
            null
        }
    }

    private companion object {
        const val TAG = "RoomTrashRepository"
        const val PAGE_SIZE = 60

        /** Stays far below SQLite's bound-parameter limit. */
        const val SQL_CHUNK = 500
    }
}
