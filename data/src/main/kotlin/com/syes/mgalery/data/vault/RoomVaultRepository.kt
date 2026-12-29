package com.syes.mgalery.data.vault

import com.syes.mgalery.data.db.RestoreStart
import com.syes.mgalery.data.db.VaultDao
import com.syes.mgalery.data.db.VaultJobSeed
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.model.VaultMoveOutOutcome
import com.syes.mgalery.domain.model.VaultOverview
import com.syes.mgalery.domain.repository.VaultRepository
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

class RoomVaultRepository @Inject constructor(
    private val dao: VaultDao,
    private val storage: VaultStorage,
    private val scheduler: VaultMoveScheduler,
    private val originals: VaultOriginals,
) : VaultRepository {

    // Name allocation checks the disk (`VaultStorage.newName`): off the caller's thread.
    override suspend fun enqueueMoveIn(mediaIds: List<Long>): Int = withContext(Dispatchers.IO) {
        val originals = mediaIds.distinct()
        if (originals.isEmpty()) return@withContext 0
        // Two names per original, distinct from each other and from every other name of this batch
        // (`newName` only checks files on disk, which do not exist yet).
        val used = HashSet<String>()
        fun fresh(): String {
            while (true) {
                val name = storage.newName()
                if (used.add(name)) return name
            }
        }
        val seeds = originals.map { VaultJobSeed(it, fileName = fresh(), thumbName = fresh()) }
        val created = dao.enqueueMoveIn(seeds).size
        // The worker drains the journal; a worker about to finish still picks this up (append).
        if (created > 0) scheduler.schedule()
        created
    }

    /**
     * Per id: an ENCRYPTED item whose original was never deleted is simply cancelled (tags back
     * on the original, files deleted, nothing written); otherwise the item becomes RESTORING (or
     * already is) and the worker restores it. Anything else is skipped.
     */
    override suspend fun enqueueMoveOut(vaultIds: List<Long>): VaultMoveOutOutcome =
        withContext(Dispatchers.IO) {
            // Never while the silent deletion of originals runs: cancelling an item deletes its
            // encrypted copy, and the original would be deleted right after (both copies gone).
            originals.withLifecycleLock {
                var handled = 0
                var deferred = 0
                var restoring = false
                for (id in vaultIds.distinct()) {
                    // The dialog that deletes this original is open: decide after it is answered.
                    if (originals.deletionInFlight(id)) {
                        deferred++
                        continue
                    }
                    // Never cancel on a stale index: the original may be gone already.
                    if (!originals.confirmOriginalOf(id)) continue
                    val cancelled = dao.cancelEncrypted(id)
                    if (cancelled.applied) {
                        cancelled.fileName?.let(storage::delete)
                        cancelled.thumbName?.let(storage::delete)
                        handled++
                        continue
                    }
                    when (dao.beginRestore(id)) {
                        RestoreStart.STARTED -> {
                            handled++
                            restoring = true
                        }

                        RestoreStart.ALREADY_RESTORING -> {
                            // An explicit request: a fresh set of attempts (not on resume).
                            dao.resetRestoreAttempts(id)
                            handled++
                            restoring = true
                        }

                        RestoreStart.USE_CANCEL, RestoreStart.NOT_ELIGIBLE -> Unit
                    }
                }
                if (restoring) scheduler.schedule()
                VaultMoveOutOutcome(handled, deferred)
            }
        }

    override suspend fun secureVanishedOriginals(): Int = originals.secureVanishedOriginals()

    /** One query, one row: the six counts can never be observed half updated. */
    override fun observeOverview(): Flow<VaultOverview> = dao.overviewCounts().map {
        VaultOverview(
            queued = it.queued,
            running = it.running,
            failed = it.failed,
            awaitingOriginalDelete = it.encrypted,
            restoring = it.restoring,
            secured = it.secured,
            needsLocationAccess = it.needsLocation,
        )
    }.distinctUntilChanged()

    override suspend fun requestOriginalsDelete(): ConsentRequest? = originals.request()

    override suspend fun completeOriginalsDelete(request: ConsentRequest, granted: Boolean): Int =
        originals.complete(request, granted)
}
