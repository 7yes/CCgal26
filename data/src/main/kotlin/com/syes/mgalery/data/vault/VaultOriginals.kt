package com.syes.mgalery.data.vault

import android.util.Log
import com.syes.mgalery.data.db.MediaDao
import com.syes.mgalery.data.db.MediaUri
import com.syes.mgalery.data.db.VaultDao
import com.syes.mgalery.data.db.VaultItemEntity
import com.syes.mgalery.data.db.VaultItemState
import com.syes.mgalery.data.sync.MediaSyncer
import com.syes.mgalery.data.trash.ConsentRequestFactory
import com.syes.mgalery.domain.model.ConsentKind
import com.syes.mgalery.domain.model.ConsentRequest
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * One lock for the sequences that decide the fate of an original: the worker's silent deletion
 * (request, send, complete) and `enqueueMoveOut`. Without it a move-out could cancel an item (delete
 * its encrypted copy) while the system deletes the original: both copies gone. Not reentrant.
 */
@Singleton
class VaultLifecycleLock @Inject constructor() {
    private val mutex = Mutex()

    suspend fun <T> withLock(block: suspend () -> T): T = mutex.withLock { block() }
}

/**
 * Step 5 of a move-in (spec §5.3, D2): deleting the ORIGINALS of ENCRYPTED items, with consent.
 * An item only becomes SECURED once its original is verifiably gone from the index; a refusal
 * keeps it ENCRYPTED (the "Finish securing" banner), nothing is ever deleted silently.
 *
 * Per ENCRYPTED item, [request] decides (after asking MediaStore again about the candidates):
 * - original row gone from `media`: secured at once;
 * - original row there but another fingerprint (reused id, or the file was edited elsewhere):
 *   secured at once, and that other photo is NEVER put in a request;
 * - trashed or unavailable row: left alone for now;
 * - the encrypted copy is not intact (file or thumbnail missing, header not authentic, size not
 *   the vault row's, keys missing): left alone, the original is the only good copy;
 * - otherwise: part of the request.
 *
 * The ids of a built request are IN FLIGHT until [complete] (any outcome) or [IN_FLIGHT_TTL_MS]:
 * `enqueueMoveOut` defers such an item instead of cancelling it under the open dialog.
 */
@Singleton
class VaultOriginals internal constructor(
    private val dao: VaultDao,
    private val mediaDao: MediaDao,
    private val syncer: MediaSyncer,
    private val requests: ConsentRequestFactory,
    private val lock: VaultLifecycleLock,
    private val clock: () -> Long,
    private val intact: suspend (VaultItemEntity) -> Boolean,
) {
    @Inject
    constructor(
        dao: VaultDao,
        mediaDao: MediaDao,
        syncer: MediaSyncer,
        requests: ConsentRequestFactory,
        storage: VaultStorage,
        cipher: VaultCipher,
        keys: VaultKeyProvider,
        lock: VaultLifecycleLock,
    ) : this(
        dao,
        mediaDao,
        syncer,
        requests,
        lock,
        System::currentTimeMillis,
        { item -> itemIsIntact(item, mediaDao, storage, cipher, keys) },
    )

    /** For tests that fake the vault rows: the copy is taken as intact. */
    internal constructor(
        dao: VaultDao,
        mediaDao: MediaDao,
        syncer: MediaSyncer,
        requests: ConsentRequestFactory,
    ) : this(dao, mediaDao, syncer, requests, VaultLifecycleLock(), System::currentTimeMillis, {
        true
    })

    /** Tests with real files. */
    internal constructor(
        dao: VaultDao,
        mediaDao: MediaDao,
        syncer: MediaSyncer,
        requests: ConsentRequestFactory,
        storage: VaultStorage,
        cipher: VaultCipher,
        keys: VaultKeyProvider,
    ) : this(dao, mediaDao, syncer, requests, storage, cipher, keys, VaultLifecycleLock())

    private val inFlight = ConcurrentHashMap<Long, Long>()

    /** Runs [block] holding the vault lifecycle lock (see [VaultLifecycleLock]). */
    suspend fun <T> withLifecycleLock(block: suspend () -> T): T = lock.withLock(block)

    /** Whether the deletion of this item's original is in a consent request still open. */
    suspend fun deletionInFlight(vaultId: Long): Boolean {
        val originalId = dao.item(vaultId)?.originalMediaId ?: return false
        val deadline = inFlight[originalId] ?: return false
        if (clock() > deadline) {
            inFlight.remove(originalId)
            return false
        }
        return true
    }

    /**
     * Before an ENCRYPTED item is cancelled (its encrypted copy deleted, the original kept), asks
     * MediaStore whether the original still exists: the index can lag behind a consent deletion
     * (a process death, a missed change notification). A vanished row is dropped by the refresh
     * and the item is then restored from the vault instead. False when MediaStore cannot be read:
     * the caller must not cancel.
     */
    suspend fun confirmOriginalOf(vaultId: Long): Boolean {
        val originalId = dao.item(vaultId)?.takeIf { it.state == VaultItemState.ENCRYPTED }
            ?.originalMediaId ?: return true
        return try {
            syncer.refresh(listOf(originalId))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't confirm an original (${e.javaClass.simpleName})")
            false
        }
    }

    /**
     * At most [MAX_PER_REQUEST] originals; null when nothing is left to delete. Holds the lifecycle
     * lock for the whole build (refresh, integrity reads, in-flight registration), so a move-out
     * cannot cancel an item between its Delete verdict and the registration. The silent path, which
     * already holds the lock, calls [requestWithinLock].
     */
    suspend fun request(): ConsentRequest? = lock.withLock { requestWithinLock() }

    /** [request] for a caller that already holds the lifecycle lock (it is not reentrant). */
    internal suspend fun requestWithinLock(): ConsentRequest? {
        refreshCandidates()
        val toDelete = ArrayList<MediaUri>()
        var secured = 0
        for (item in dao.itemsByState(VaultItemState.ENCRYPTED)) {
            if (toDelete.size >= MAX_PER_REQUEST) break
            val originalId = item.originalMediaId ?: continue
            when (val verdict = verdictOf(item)) {
                Verdict.Secured -> {
                    dao.completeOriginalRemoval(originalId)
                    secured++
                }

                is Verdict.Delete -> toDelete += MediaUri(originalId, verdict.uri)

                Verdict.Wait -> Unit
            }
        }
        if (secured > 0) dao.scrubWal()
        if (toDelete.isEmpty()) return null
        val request = try {
            requests.create(ConsentKind.VAULT_ORIGINALS, toDelete)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A Binder call: it can fail, e.g. when the URI list is too large for one transaction.
            Log.w(TAG, "Couldn't build a request for ${toDelete.size} originals", e)
            return null
        }
        val deadline = clock() + IN_FLIGHT_TTL_MS
        toDelete.forEach { inFlight[it.id] = deadline }
        return request
    }

    /**
     * Secures every ENCRYPTED item whose original is already gone or is another photo, WITHOUT
     * building a request (nothing to ask the user). Returns how many became SECURED.
     */
    suspend fun secureVanishedOriginals(): Int {
        refreshCandidates()
        var secured = 0
        for (item in dao.itemsByState(VaultItemState.ENCRYPTED)) {
            val originalId = item.originalMediaId ?: continue
            if (verdictOf(item) == Verdict.Secured) {
                dao.completeOriginalRemoval(originalId)
                secured++
            }
        }
        if (secured > 0) dao.scrubWal()
        return secured
    }

    /** Returns how many items became SECURED; never throws (the next sync reconciles). */
    suspend fun complete(request: ConsentRequest, granted: Boolean): Int {
        try {
            if (!granted) return 0
            // MediaStore already applied it: finish even if the caller leaves.
            return withContext(NonCancellable) {
                try {
                    if (!syncer.refresh(request.mediaIds)) return@withContext 0
                    val asked = request.mediaIds.toHashSet()
                    var secured = 0
                    for (item in dao.itemsByState(VaultItemState.ENCRYPTED)) {
                        val originalId = item.originalMediaId ?: continue
                        if (originalId !in asked || verdictOf(item) != Verdict.Secured) continue
                        dao.completeOriginalRemoval(originalId)
                        secured++
                    }
                    if (secured > 0) dao.scrubWal()
                    secured
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Couldn't finish an approved originals request", e)
                    0
                }
            }
        } finally {
            request.mediaIds.forEach { inFlight.remove(it) }
        }
    }

    /** A request is built from a fresh index: ask MediaStore again about every candidate. */
    private suspend fun refreshCandidates() {
        val ids = dao.itemsByState(VaultItemState.ENCRYPTED).mapNotNull { it.originalMediaId }
        if (ids.isEmpty()) return
        try {
            syncer.refresh(ids)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't refresh the originals (${e.javaClass.simpleName})")
        }
    }

    private sealed interface Verdict {
        /** The original is gone, or is another photo now: nothing left to delete. */
        data object Secured : Verdict

        data class Delete(val uri: String) : Verdict

        data object Wait : Verdict
    }

    private suspend fun verdictOf(item: VaultItemEntity): Verdict {
        val originalId = item.originalMediaId ?: return Verdict.Wait
        val row = mediaDao.get(originalId)
        val fingerprint = item.originalFingerprint
        return when {
            row == null || row.isVault -> Verdict.Secured

            fingerprint == null || row.fingerprint != fingerprint -> Verdict.Secured

            row.isTrashed || !row.isAvailable -> Verdict.Wait

            // Un-privated meanwhile: the reconcile gives the item back to its original, which
            // must not be deleted (nor offered for deletion) in the meantime.
            !dao.hasPrivateTag(item.mediaId) -> Verdict.Wait

            !intact(item) -> Verdict.Wait

            else -> Verdict.Delete(row.uri)
        }
    }

    companion object {
        private const val TAG = "VaultOriginals"

        /** Stays far below SQLite's bound-parameter limit and the Binder transaction size. */
        const val MAX_PER_REQUEST = 500

        /** A dialog nobody answers must not defer a restore for ever. */
        const val IN_FLIGHT_TTL_MS = 10L * 60 * 1000
    }
}

/**
 * The encrypted copy of [item] can be trusted before its original is deleted: keys present, the
 * file (and the thumbnail, when there is one) exists, its header authenticates and the plaintext
 * size is the vault row's.
 */
internal suspend fun itemIsIntact(
    item: VaultItemEntity,
    mediaDao: MediaDao,
    storage: VaultStorage,
    cipher: VaultCipher,
    keys: VaultKeyProvider,
): Boolean {
    val size = mediaDao.get(item.mediaId)?.size ?: return false
    return withContext(Dispatchers.IO) {
        try {
            keys.requireExistingKeys()
            val file = storage.itemFile(item.fileName)
            if (!file.isFile) return@withContext false
            if (item.thumbName != null && !storage.thumbFile(item.thumbName).isFile) {
                return@withContext false
            }
            cipher.openChannel(file, item.mediaId).use { it.size() == size }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }
}
