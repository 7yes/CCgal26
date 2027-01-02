package com.syes.mgalery.data.vault

import android.util.Log
import com.syes.mgalery.data.db.ItemDeletion
import com.syes.mgalery.data.db.RestoreStart
import com.syes.mgalery.data.db.VAULT_MAX_ATTEMPTS
import com.syes.mgalery.data.db.VaultDao
import com.syes.mgalery.data.db.VaultJobSeed
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.model.VaultDeleteOutcome
import com.syes.mgalery.domain.model.VaultMoveOutOutcome
import com.syes.mgalery.domain.model.VaultOverview
import com.syes.mgalery.domain.repository.VaultRepository
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

class RoomVaultRepository @Inject constructor(
    private val dao: VaultDao,
    private val storage: VaultStorage,
    private val scheduler: VaultMoveScheduler,
    private val originals: VaultOriginals,
    private val gate: VaultGate,
    /** Share grants of an item die with it (plan §5.7): must be THE store the provider reads. */
    private val shares: ShareGrantStore,
) : VaultRepository,
    VaultReconciler {

    /** For tests that do not exercise the gate or share grants: it is open, the store is its own. */
    internal constructor(
        dao: VaultDao,
        storage: VaultStorage,
        scheduler: VaultMoveScheduler,
        originals: VaultOriginals,
    ) : this(dao, storage, scheduler, originals, VaultGate { true }, ShareGrantStore())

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
        moveOut(vaultIds, explicit = true)

    /**
     * [explicit]: the user asked (an item already RESTORING gets a fresh set of attempts). A
     * reconcile is not explicit: the attempt limit is what stops a restore that cannot work from
     * retrying for ever, so nothing automatic may lift it.
     */
    private suspend fun moveOut(vaultIds: List<Long>, explicit: Boolean): VaultMoveOutOutcome =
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
                            if (explicit) dao.resetRestoreAttempts(id)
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

    override suspend fun withoutPrivateTag(mediaIds: List<Long>): List<Long> {
        val ids = mediaIds.filter { it > 0 }.distinct()
        return if (ids.isEmpty()) emptyList() else dao.ordinaryWithoutPrivateTag(ids)
    }

    override suspend fun reconcile(): VaultMoveOutOutcome {
        // A stalled restore whose tag came back has nothing left to restore: back to SECURED.
        dao.stalledRestoresWithPrivateTag().forEach { dao.abortRestore(it, null) }
        val ids = dao.itemsWithoutPrivateTag()
        val outcome = if (ids.isEmpty()) VaultMoveOutOutcome(0) else moveOut(ids, explicit = false)
        // A restore a worker was not running (killed, never scheduled) keeps moving while it has
        // attempts left; one out of attempts stays put and shows up as needing attention.
        if (dao.runnableRestores(VAULT_MAX_ATTEMPTS).isNotEmpty()) scheduler.scheduleIfPending()
        return outcome
    }

    override suspend fun retryStalledRestores(): VaultMoveOutOutcome {
        val ids = dao.stalledRestoreIds()
        return if (ids.isEmpty()) VaultMoveOutOutcome(0) else moveOut(ids, explicit = true)
    }

    /**
     * Permanent deletion (spec §5.4). Needs the gate open (checked again once the lock is ours:
     * the gate may close while waiting) and the vault lifecycle lock, so it never interleaves with
     * a move-out's cancel or the silent deletion of originals. Per item, one transaction decides
     * (only SECURED goes: an ENCRYPTED item's original is still readable by other apps and a
     * RESTORING one is mid-flight) and deletes the rows FIRST; the files follow. A crash in between
     * leaves orphan ciphertext the sweeper removes, never a row without files. The step is not
     * cancellable: a cancelled caller must not strand the files.
     */
    override suspend fun deleteItems(vaultIds: List<Long>): VaultDeleteOutcome =
        withContext(Dispatchers.IO) {
            val ids = vaultIds.filter { it < 0 }.distinct()
            if (ids.isEmpty()) return@withContext VaultDeleteOutcome(0)
            if (!gate.isOpen()) return@withContext VaultDeleteOutcome.LOCKED
            val outcome = originals.withLifecycleLock {
                if (!gate.isOpen()) return@withLifecycleLock VaultDeleteOutcome.LOCKED
                var deleted = 0
                var busy = 0
                var failed = 0
                for (id in ids) {
                    // One failing item (database, I/O) must not hide what the others did.
                    try {
                        withContext(NonCancellable) {
                            val result = dao.deleteSecuredItem(id)
                            when (result.result) {
                                ItemDeletion.Result.DELETED -> {
                                    shares.revoke(listOf(id))
                                    deleteFilesQuietly(result.fileName, result.thumbName)
                                    deleted++
                                }

                                ItemDeletion.Result.BUSY -> busy++

                                ItemDeletion.Result.MISSING -> Unit
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Couldn't delete a vault item (${e.javaClass.simpleName})")
                        failed++
                    }
                }
                VaultDeleteOutcome(deleted = deleted, busy = busy, failed = failed)
            }
            // Outside the transaction and the lock: the deleted rows' folder, date and fingerprint
            // would otherwise linger in the write-ahead log (same as VaultOriginals).
            if (outcome.deleted > 0) dao.scrubWal()
            outcome
        }

    /** The rows are gone already: a file that cannot be removed is left to the sweeper. */
    private fun deleteFilesQuietly(vararg names: String?) {
        for (name in names) {
            if (name == null) continue
            try {
                storage.delete(name)
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't delete a vault file (${e.javaClass.simpleName})")
            }
        }
    }

    override suspend fun restoredIfTagDeleted(tagId: Long): Int =
        dao.countLosingLastPrivateTag(tagId)

    override suspend fun resumePending() = scheduler.scheduleIfPending()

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
            stalledRestores = it.stalledRestores,
        )
    }.distinctUntilChanged()

    override suspend fun requestOriginalsDelete(): ConsentRequest? = originals.request()

    override suspend fun completeOriginalsDelete(request: ConsentRequest, granted: Boolean): Int =
        originals.complete(request, granted)

    private companion object {
        const val TAG = "VaultRepository"
    }
}
