package com.syes.mgalery.data.vault

import android.util.Log
import com.syes.mgalery.data.db.MEDIA_TYPE_VIDEO
import com.syes.mgalery.data.db.MediaDao
import com.syes.mgalery.data.db.MediaEntity
import com.syes.mgalery.data.db.MoveInCommit
import com.syes.mgalery.data.db.VAULT_VOLUME
import com.syes.mgalery.data.db.VaultDao
import com.syes.mgalery.data.db.VaultItemEntity
import com.syes.mgalery.data.db.VaultItemState
import com.syes.mgalery.data.db.VaultJobEntity
import com.syes.mgalery.data.db.VaultJobState
import com.syes.mgalery.data.db.toMediaType
import com.syes.mgalery.data.sync.MediaSyncer
import com.syes.mgalery.domain.model.MediaType
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

const val PLACEHOLDER_PHOTO_NAME = "Private photo"
const val PLACEHOLDER_VIDEO_NAME = "Private video"

/**
 * Why a move-in did not commit. Persisted by name in `vault_job.lastError` (never a name or hash).
 * [retryable]: the same job may succeed later without anyone changing the original.
 */
enum class MoveFailure(val retryable: Boolean) {
    /** Original missing, in the bin, unavailable or already a vault row. */
    ORIGINAL_UNAVAILABLE(false),

    /** The bytes read differ in size from the indexed size: the file changed under the copy. */
    ORIGINAL_CHANGED(false),

    /** The original left the index or changed fingerprint before the commit. */
    ORIGINAL_GONE(false),
    NO_SPACE(true),

    /** The encrypted copy did not decrypt to the plaintext (size or hash). */
    VERIFY_FAILED(true),

    /** Keystore or key material unavailable. The job is left QUEUED (not FAILED). */
    KEYS_UNAVAILABLE(true),

    /** ACCESS_MEDIA_LOCATION is missing: only a redacted copy could be made. Left QUEUED. */
    LOCATION_ACCESS_NEEDED(true),

    /** Unexpected read/write failure. */
    IO_ERROR(true),
}

sealed interface MoveInResult {
    data class Committed(val vaultId: Long) : MoveInResult

    data class Failed(val reason: MoveFailure, val retryable: Boolean) : MoveInResult

    /** The job no longer exists (committed earlier or cancelled): nothing to do. */
    data object Skipped : MoveInResult

    /** The caller asked to stop mid-move: the job is back to QUEUED and resumable, no files left. */
    data object Stopped : MoveInResult
}

/**
 * Why a move-out did not finish. Persisted by name in `vault_item.lastError` (never a name or
 * hash). The item always stays RESTORING with its encrypted copy.
 */
enum class RestoreFailure(val retryable: Boolean) {
    /** The metadata blob does not decrypt or parse. */
    META_UNREADABLE(false),

    /** The vault file fails authentication (tampered, truncated, wrong key). */
    VAULT_FILE_CORRUPT(false),
    NO_SPACE(true),

    /** What was written (or read back) differs in size or hash from the metadata. */
    VERIFY_FAILED(true),

    /** Published, but the new row did not show up in the index. */
    NOT_INDEXED(true),

    /** Keystore or key material unavailable. */
    KEYS_UNAVAILABLE(true),

    /** MediaStore or storage refused or failed. */
    IO_ERROR(true),
}

sealed interface MoveOutResult {
    /** [dateRestored]: what became of DATE_TAKEN (what the real MediaProvider did, for Task 25). */
    data class Restored(
        val newMediaId: Long,
        val dateRestored: DateRestore = DateRestore.NOT_NEEDED,
    ) : MoveOutResult

    data class Failed(val reason: RestoreFailure, val retryable: Boolean) : MoveOutResult

    /** The item is not RESTORING (anymore): nothing to do. */
    data object Skipped : MoveOutResult

    /** The caller asked to stop: the pending row is deleted, the item stays RESTORING. */
    data object Stopped : MoveOutResult

    /**
     * The vault row turned private again before the restore could finish: the restored file was
     * removed and the item is back to SECURED with its encrypted copy. Not a failure.
     */
    data object ReSecured : MoveOutResult
}

/**
 * The journaled move-in of one original into the encrypted vault. Order per job: key gate, checks,
 * leftover cleanup, copy (encrypt + hash), metadata, thumbnail, verify, rename, ONE database
 * commit ([VaultDao.commitMoveIn]). The original is never touched; a RUNNING job always restarts
 * from scratch. Expected failures come back as [MoveInResult.Failed]: permanent ones mark the
 * journal job FAILED (`lastError` = reason), retryable ones FAILED too except
 * [MoveFailure.KEYS_UNAVAILABLE], which leaves it QUEUED. Unexpected exceptions (a crash)
 * propagate and leave the journal and files for the next run. Nothing sensitive is logged.
 */
@Singleton
class VaultMover internal constructor(
    private val dao: VaultDao,
    private val mediaDao: MediaDao,
    private val keys: VaultKeyProvider,
    private val cipher: VaultCipher,
    private val storage: VaultStorage,
    private val reader: OriginalReader,
    private val thumbnails: ThumbnailMaker,
    private val details: OriginalDetails,
    private val probe: MoveProbe,
    private val writer: MediaStoreWriter,
    private val syncer: MediaSyncer,
    private val space: ExternalSpace,
    private val outProbe: MoveOutProbe,
    private val clock: () -> Long,
) {
    @Inject
    constructor(
        dao: VaultDao,
        mediaDao: MediaDao,
        keys: VaultKeyProvider,
        cipher: VaultCipher,
        storage: VaultStorage,
        reader: OriginalReader,
        thumbnails: ThumbnailMaker,
        details: OriginalDetails,
        probe: MoveProbe,
        writer: MediaStoreWriter,
        syncer: MediaSyncer,
        space: ExternalSpace,
        outProbe: MoveOutProbe,
    ) : this(
        dao,
        mediaDao,
        keys,
        cipher,
        storage,
        reader,
        thumbnails,
        details,
        probe,
        writer,
        syncer,
        space,
        outProbe,
        System::currentTimeMillis,
    )

    // One move at a time: tmp names and the journal row are per job, and a duplicate worker must
    // not interleave with a running one.
    private val gate = Mutex()

    /** Files of the attempt in flight, so a failure can remove them. */
    private class Attempt {
        val tmp = mutableListOf<File>()

        /** [VaultDao.startAttempt] ran: the attempt is already counted in the journal. */
        var started = false
        var committedNames: List<String> = emptyList()

        /** [VaultDao.commitMoveIn] applied: the committed files belong to an item now. */
        @Volatile
        var committed = false

        fun discard(storage: VaultStorage) {
            tmp.forEach { it.delete() }
            if (!committed) committedNames.forEach { storage.delete(it) }
        }
    }

    /**
     * [shouldContinue] is polled while copying and between steps; when it answers false (the
     * worker was stopped) the move is abandoned: tmp files deleted, the job back to QUEUED with
     * the attempt not counted, and [MoveInResult.Stopped] returned. A cancelled coroutine gets the
     * same cleanup and the cancellation is rethrown.
     */
    suspend fun moveIn(
        originalMediaId: Long,
        shouldContinue: () -> Boolean = { true },
    ): MoveInResult = gate.withLock {
        withContext(Dispatchers.IO) { run(originalMediaId, shouldContinue) }
    }

    private suspend fun run(originalMediaId: Long, shouldContinue: () -> Boolean): MoveInResult {
        val job = dao.job(originalMediaId) ?: return MoveInResult.Skipped
        val attempt = Attempt()
        return try {
            execute(job, attempt, shouldContinue)
        } catch (e: CancellationException) {
            // Stopped: leave the job resumable even when this coroutine is already cancelled. After
            // the commit there is nothing to undo: the item is there and owns its files.
            withContext(NonCancellable) {
                attempt.discard(storage)
                if (attempt.started && !attempt.committed) {
                    dao.requeueStopped(originalMediaId, clock())
                }
            }
            if (!currentCoroutineContext().isActive) throw e
            if (attempt.committed) MoveInResult.Committed(job.vaultId) else MoveInResult.Stopped
        } catch (e: Exception) {
            // Everything else (a SecurityException under a partial grant, a provider dying, ...) is a
            // failure of this job, never a RUNNING job that re-encrypts at every process start.
            withContext(NonCancellable) { failUnexpected(job, attempt, e) }
        }
    }

    private suspend fun failUnexpected(
        job: VaultJobEntity,
        attempt: Attempt,
        e: Exception,
    ): MoveInResult {
        if (attempt.committed) return MoveInResult.Committed(job.vaultId)
        // The class name only (never a message: it may carry a path or a name).
        Log.w(TAG, "Move-in attempt failed: ${e.javaClass.name}")
        attempt.discard(storage)
        return when (e) {
            is VaultKeyException ->
                fail(job, MoveFailure.KEYS_UNAVAILABLE, attempt, VaultJobState.QUEUED)

            is LocationAccessNeededException -> {
                // Waiting for a permission is not an attempt: back to QUEUED, not counted.
                if (attempt.started) dao.requeueStopped(job.originalMediaId, clock())
                dao.updateJobState(
                    job.originalMediaId,
                    VaultJobState.QUEUED,
                    MoveFailure.LOCATION_ACCESS_NEEDED.name,
                    clock(),
                )
                MoveInResult.Failed(MoveFailure.LOCATION_ACCESS_NEEDED, true)
            }

            is SecurityException -> fail(job, MoveFailure.ORIGINAL_UNAVAILABLE, attempt)

            else -> fail(job, MoveFailure.IO_ERROR, attempt)
        }
    }

    /** The pending MediaStore row of the move-out in flight, for cleanup. */
    private class OutAttempt {
        var pending: PendingMedia? = null
        var published = false

        /** [VaultDao.finishRestore] applied: the pending row is the user's file now. */
        @Volatile
        var restoredId: Long? = null
        var dateRestored = DateRestore.NOT_NEEDED
    }

    /** The vault file does not authenticate or cannot be read (tamper, truncation, wrong key). */
    private class VaultFileCorrupt(cause: Throwable) : Exception(cause)

    /**
     * Brings a RESTORING item back into the public gallery (spec 5.4). Order: key gate, metadata,
     * cleanup of an interrupted attempt's pending row, space check, pending insert (its uri is
     * stored at once), decrypting write with hash, verification (against the metadata and by
     * reading back what MediaStore holds), publish, index, then ONE database step
     * ([VaultDao.finishRestore]) and only after it the encrypted files are deleted. Any failure
     * deletes the pending row and leaves the item RESTORING with its vault copy and `lastError`
     * (the attempt is counted); a stop ([shouldContinue] false or cancellation) does the same but
     * is not counted. A crash (an unexpected exception) leaves the pending uri for the next run.
     */
    suspend fun moveOut(vaultId: Long, shouldContinue: () -> Boolean = { true }): MoveOutResult =
        gate.withLock {
            withContext(Dispatchers.IO) { runOut(vaultId, shouldContinue) }
        }

    private suspend fun runOut(vaultId: Long, shouldContinue: () -> Boolean): MoveOutResult {
        val item = dao.item(vaultId)
        if (item == null || item.state != VaultItemState.RESTORING) return MoveOutResult.Skipped
        val attempt = OutAttempt()
        return try {
            executeOut(item, attempt, shouldContinue)
        } catch (_: VaultKeyException) {
            failOut(vaultId, RestoreFailure.KEYS_UNAVAILABLE, attempt)
        } catch (_: VaultFileCorrupt) {
            failOut(vaultId, RestoreFailure.VAULT_FILE_CORRUPT, attempt)
        } catch (_: IOException) {
            failOut(vaultId, RestoreFailure.IO_ERROR, attempt)
        } catch (_: GeneralSecurityException) {
            failOut(vaultId, RestoreFailure.IO_ERROR, attempt)
        } catch (e: CancellationException) {
            // After the finish there is nothing to undo (discardOut finds no pending row).
            withContext(NonCancellable) { discardOut(vaultId, attempt) }
            if (!currentCoroutineContext().isActive) throw e
            attempt.restoredId?.let { MoveOutResult.Restored(it, attempt.dateRestored) }
                ?: MoveOutResult.Stopped
        } catch (e: Exception) {
            attempt.restoredId?.let { return MoveOutResult.Restored(it, attempt.dateRestored) }
            Log.w(TAG, "Move-out attempt failed: ${e.javaClass.name}")
            failOut(vaultId, RestoreFailure.IO_ERROR, attempt)
        }
    }

    private suspend fun executeOut(
        item: VaultItemEntity,
        attempt: OutAttempt,
        shouldContinue: () -> Boolean,
    ): MoveOutResult {
        val vaultId = item.mediaId
        keys.requireExistingKeys()
        val meta = try {
            VaultMeta.fromJsonBytes(
                cipher.decryptBytes(item.metaBlob, vaultId, VaultCipher.Purpose.META),
            )
        } catch (e: VaultKeyException) {
            throw e
        } catch (_: Exception) {
            return failOut(vaultId, RestoreFailure.META_UNREADABLE, attempt)
        }

        // An interrupted attempt's row (pending or even published) goes first: start from scratch.
        item.restoreUri?.let { uri ->
            writer.delete(uri)
            dao.setRestoreUri(vaultId, null)
            // Veil's own row, its file just deleted: forget it in the index directly (no query to
            // MediaStore, no wait for the sync's mutex).
            uri.substringAfterLast('/').toLongOrNull()?.let { id ->
                bestEffort { dao.removeIndexRow(id) }
            }
        }
        stopIfAsked(shouldContinue)

        // Private again before anything is written: nothing to publish, back to SECURED.
        if (dao.hasPrivateTag(vaultId)) {
            dao.abortRestore(vaultId, null)
            return MoveOutResult.ReSecured
        }

        if (space.usableBytes() < meta.plainSize) {
            return failOut(vaultId, RestoreFailure.NO_SPACE, attempt)
        }

        val mediaType =
            if (meta.mimeType.startsWith("video/")) MediaType.Video else MediaType.Image
        val pending = writer.insertPending(
            NewMediaSpec(meta.name, meta.mimeType, mediaType, meta.relativePath, meta.takenAt),
        )
        attempt.pending = pending
        // Right away, before a byte is written: a crash from here on can clean up after itself.
        dao.setRestoreUri(vaultId, pending.uri)
        outProbe.reached(MoveOutStep.INSERTED)
        stopIfAsked(shouldContinue)

        // Decrypt into MediaStore, hashing on the way.
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        val vaultFile = try {
            cipher.openStream(storage.itemFile(item.fileName), vaultId)
        } catch (e: VaultKeyException) {
            throw e
        } catch (e: Exception) {
            throw VaultFileCorrupt(e)
        }
        vaultFile.use { input ->
            writer.openOutput(pending).use { output ->
                val buf = ByteArray(BUFFER_SIZE)
                while (true) {
                    stopIfAsked(shouldContinue)
                    val n = try {
                        input.read(buf)
                    } catch (e: IOException) {
                        throw VaultFileCorrupt(e)
                    }
                    if (n < 0) break
                    digest.update(buf, 0, n)
                    size += n
                    output.write(buf, 0, n)
                }
            }
        }
        outProbe.reached(MoveOutStep.WRITTEN)
        if (!matches(meta, size, digest.digest())) {
            return failOut(vaultId, RestoreFailure.VERIFY_FAILED, attempt)
        }

        // What MediaStore holds must be what was decrypted.
        val back = MessageDigest.getInstance("SHA-256")
        var backSize = 0L
        writer.openInput(pending).use { input ->
            val buf = ByteArray(BUFFER_SIZE)
            while (true) {
                stopIfAsked(shouldContinue)
                val n = input.read(buf)
                if (n < 0) break
                back.update(buf, 0, n)
                backSize += n
            }
        }
        if (!matches(meta, backSize, back.digest())) {
            return failOut(vaultId, RestoreFailure.VERIFY_FAILED, attempt)
        }
        // On disk before the encrypted copy can go: a power loss must not leave neither.
        writer.sync(pending)
        outProbe.reached(MoveOutStep.VERIFIED)
        stopIfAsked(shouldContinue)

        // The last check before the file becomes visible to every app (minutes after the first one
        // for a big video): a private tag put on the vault row since then keeps it unpublished.
        // One added after this moment is caught by `finishRestore`, which removes the copy again.
        if (dao.hasPrivateTag(vaultId)) return reSecure(vaultId, pending, attempt)
        writer.publish(pending)
        attempt.published = true
        outProbe.reached(MoveOutStep.PUBLISHED)
        // MediaProvider can drop DATE_TAKEN when a pending row is published: ask again, never fatal.
        meta.takenAt?.let { taken ->
            val outcome = try {
                writer.restoreDateTaken(pending, taken)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                DateRestore.IGNORED
            }
            attempt.dateRestored = outcome
            if (outcome == DateRestore.IGNORED && dateWarned.compareAndSet(false, true)) {
                Log.w(TAG, "The original date could not be restored")
            }
        }
        stopIfAsked(shouldContinue)

        val indexed = try {
            syncer.index(pending.volume, listOf(pending.id))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        if (!indexed || mediaDao.get(pending.id)?.takeUnless { it.isVault } == null) {
            return failOut(vaultId, RestoreFailure.NOT_INDEXED, attempt)
        }
        outProbe.reached(MoveOutStep.INDEXED)

        // The one database step; the encrypted files go only after it applied. Not cancellable and
        // flagged: no later failure or cancellation may delete the restored file or skip the files.
        val done = withContext(NonCancellable) {
            val result = dao.finishRestore(vaultId, pending.id)
            if (result.applied) {
                attempt.pending = null
                attempt.restoredId = pending.id
                result.fileName?.let { storage.delete(it) }
                result.thumbName?.let { storage.delete(it) }
            }
            result
        }
        if (done.reSecure) return reSecure(vaultId, pending, attempt)
        if (!done.applied) return failOut(vaultId, RestoreFailure.NOT_INDEXED, attempt)
        outProbe.reached(MoveOutStep.FINISHED)
        return MoveOutResult.Restored(pending.id, attempt.dateRestored)
    }

    /**
     * A private tag arrived on the vault row while it was restored: never leave it public. The
     * file is published only if the vault row had no private tag at the last check before the
     * publish; a tag added after that is caught here, by `finishRestore`, and the restored copy is
     * removed. The Veil-owned restored row goes first; only when that worked the item returns to SECURED (else
     * it stays RESTORING with its pending uri and the next run lands here again).
     */
    private suspend fun reSecure(
        vaultId: Long,
        pending: PendingMedia,
        attempt: OutAttempt,
    ): MoveOutResult = withContext(NonCancellable) {
        val removed = try {
            writer.delete(pending.uri)
            true
        } catch (_: Exception) {
            false
        }
        if (!removed) return@withContext failOut(vaultId, RestoreFailure.IO_ERROR, attempt)
        dao.abortRestore(vaultId, pending.id)
        attempt.pending = null
        MoveOutResult.ReSecured
    }

    private fun matches(meta: VaultMeta, size: Long, sha256: ByteArray): Boolean {
        val hex = sha256.joinToString("") { "%02x".format(it) }
        return size == meta.plainSize &&
            MessageDigest.isEqual(hex.toByteArray(), meta.sha256.toByteArray())
    }

    /** Deletes the pending row of a move-out in flight (the vault copy is never touched). */
    private suspend fun discardOut(vaultId: Long, attempt: OutAttempt) {
        val pending = attempt.pending ?: return
        try {
            writer.delete(pending.uri)
        } catch (_: Exception) {
            return // Kept in `restoreUri`: the next attempt deletes it first.
        }
        bestEffort { dao.setRestoreUri(vaultId, null) }
        // Veil's own row and its file is gone: a database-only removal. A MediaStore refresh here
        // could wait for the sync's mutex (a long sync holds it) inside the non-cancellable block.
        if (attempt.published) bestEffort { dao.removeIndexRow(pending.id) }
    }

    private suspend fun failOut(
        vaultId: Long,
        reason: RestoreFailure,
        attempt: OutAttempt,
    ): MoveOutResult {
        withContext(NonCancellable) {
            discardOut(vaultId, attempt)
            dao.recordRestoreFailure(vaultId, reason.name)
        }
        return MoveOutResult.Failed(reason, reason.retryable)
    }

    private suspend fun bestEffort(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Cleanup only: the next sync or attempt reconciles.
        }
    }

    private companion object {
        const val BUFFER_SIZE = 64 * 1024
        const val TAG = "VaultMover"
        val dateWarned = java.util.concurrent.atomic.AtomicBoolean(false)
    }

    private fun stopIfAsked(shouldContinue: () -> Boolean) {
        if (!shouldContinue()) throw CancellationException("Move stopped")
    }

    private suspend fun execute(
        job: VaultJobEntity,
        attempt: Attempt,
        shouldContinue: () -> Boolean,
    ): MoveInResult {
        val originalId = job.originalMediaId
        val vaultId = job.vaultId
        // A lost key preference must never silently start a new key next to existing data.
        if (dao.holdsVaultDataBesides(originalId) || storage.hasFiles()) keys.requireExistingKeys()

        var row = mediaDao.get(originalId)
        if (row == null || row.isTrashed || !row.isAvailable || row.isVault) {
            return fail(job, MoveFailure.ORIGINAL_UNAVAILABLE, attempt)
        }
        if (!storage.hasSpaceFor(row.size)) return fail(job, MoveFailure.NO_SPACE, attempt)

        removeLeftovers(job)
        val tmpItem = storage.newTmpFile()
        val tmpThumb = storage.newTmpFile()
        attempt.tmp += listOf(tmpItem, tmpThumb)
        dao.startAttempt(originalId, "${tmpItem.name},${tmpThumb.name}", clock())
        attempt.started = true

        // 3. COPY
        val sealed = reader.open(row.uri).use {
            cipher.encrypt(it, tmpItem, vaultId, VaultCipher.Purpose.ITEM, shouldContinue)
        }
        if (sealed.plainSize != row.size) {
            // The index may only lag behind an edit: ask MediaStore once before failing for good.
            val fresh = freshRowOfSize(originalId, sealed.plainSize)
            if (fresh == null) {
                attempt.discard(storage)
                return fail(job, MoveFailure.ORIGINAL_CHANGED, attempt)
            }
            row = fresh
        }
        probe.reached(MoveStep.COPIED)
        currentCoroutineContext().ensureActive()
        stopIfAsked(shouldContinue)

        // 4. METADATA (optional details never fail the move)
        val extra = try {
            details.read(row)
        } catch (_: Exception) {
            null
        }
        val meta = VaultMeta.of(row, extra, sealed.plainSize, sealed.sha256)
        val metaBlob = cipher.encryptBytes(meta.toJsonBytes(), vaultId, VaultCipher.Purpose.META)
        probe.reached(MoveStep.METADATA)

        // 5. THUMBNAIL (optional)
        val hasThumb = writeThumbnail(row, tmpThumb, vaultId)
        probe.reached(MoveStep.THUMBNAIL)
        currentCoroutineContext().ensureActive()
        stopIfAsked(shouldContinue)

        // 6. VERIFY: never continue past a failure.
        if (!cipher.verify(tmpItem, vaultId, sealed)) {
            attempt.discard(storage)
            return fail(job, MoveFailure.VERIFY_FAILED, attempt)
        }
        probe.reached(MoveStep.VERIFIED)

        // 7. Rename into place.
        attempt.committedNames = listOfNotNull(job.fileName, job.thumbName.takeIf { hasThumb })
        storage.commitItem(tmpItem, job.fileName)
        if (hasThumb) storage.commitThumb(tmpThumb, job.thumbName)
        probe.reached(MoveStep.FILES_COMMITTED)

        // 8. ONE database transaction.
        val committedRow: MediaEntity = row
        val vaultRow = vaultRowOf(committedRow, vaultId)
        val item = VaultItemEntity(
            mediaId = vaultId,
            state = VaultItemState.ENCRYPTED,
            originalMediaId = originalId,
            originalUri = row.uri,
            originalVolume = row.volumeName,
            originalFingerprint = row.fingerprint,
            fileName = job.fileName,
            thumbName = job.thumbName.takeIf { hasThumb },
            metaBlob = metaBlob,
            createdAt = clock(),
        )
        // Not cancellable: Room's suspend transaction re-checks cancellation on return, and a stop
        // after the commit must not be mistaken for one before it (the files belong to the item).
        val outcome = withContext(NonCancellable) {
            dao.commitMoveIn(vaultRow, item).also {
                if (it == MoveInCommit.COMMITTED || it == MoveInCommit.ALREADY_COMMITTED) {
                    attempt.committed = true
                }
            }
        }
        return when (outcome) {
            MoveInCommit.COMMITTED, MoveInCommit.ALREADY_COMMITTED -> {
                probe.reached(MoveStep.DB_COMMITTED)
                MoveInResult.Committed(vaultId)
            }

            MoveInCommit.ORIGINAL_GONE -> {
                attempt.discard(storage)
                fail(job, MoveFailure.ORIGINAL_GONE, attempt)
            }

            MoveInCommit.JOB_MISSING -> {
                attempt.discard(storage)
                MoveInResult.Skipped
            }
        }
    }

    /** The original's row after asking MediaStore again, when it now has [size] bytes. */
    private suspend fun freshRowOfSize(originalId: Long, size: Long): MediaEntity? {
        bestEffort { syncer.refresh(listOf(originalId)) }
        return mediaDao.get(originalId)
            ?.takeIf { !it.isTrashed && it.isAvailable && !it.isVault && it.size == size }
    }

    /**
     * Deletes what a previous attempt left: the tmp files the journal names and any committed
     * files of this job (a job still in the journal has no item, so they are orphans).
     */
    private fun removeLeftovers(job: VaultJobEntity) {
        job.tmpNames?.split(',')?.filter { it.isNotEmpty() }?.forEach { name ->
            runCatching { storage.tmpFile(name).delete() }
        }
        storage.delete(job.fileName)
        storage.delete(job.thumbName)
    }

    /** True when an encrypted thumbnail was written to [tmpThumb]. Only key failures escape. */
    private fun writeThumbnail(row: MediaEntity, tmpThumb: File, vaultId: Long): Boolean = try {
        val jpeg = thumbnails.make(row.uri, row.mediaType.toMediaType())
        if (jpeg == null || jpeg.isEmpty()) {
            false
        } else {
            val encrypted = cipher.encryptBytes(jpeg, vaultId, VaultCipher.Purpose.THUMBNAIL)
            FileOutputStream(tmpThumb).use {
                it.write(encrypted)
                it.fd.sync()
            }
            true
        }
    } catch (e: VaultKeyException) {
        throw e
    } catch (_: Exception) {
        tmpThumb.delete()
        false
    }

    private fun vaultRowOf(row: MediaEntity, vaultId: Long) = MediaEntity(
        id = vaultId,
        volumeName = VAULT_VOLUME,
        uri = "veil-vault://items/$vaultId",
        name = if (row.mediaType == MEDIA_TYPE_VIDEO) {
            PLACEHOLDER_VIDEO_NAME
        } else {
            PLACEHOLDER_PHOTO_NAME
        },
        dateTaken = row.dateTaken,
        dateAdded = row.dateAdded,
        sortKey = row.sortKey,
        size = row.size,
        width = row.width,
        height = row.height,
        mimeType = row.mimeType,
        bucketId = row.bucketId,
        bucketName = row.bucketName,
        relativePath = null,
        orientation = row.orientation,
        isTrashed = false,
        dateExpires = null,
        isAvailable = true,
        fingerprint = row.fingerprint,
        mediaType = row.mediaType,
        durationMs = row.durationMs,
        isVault = true,
    )

    private suspend fun fail(
        job: VaultJobEntity,
        reason: MoveFailure,
        attempt: Attempt,
        state: VaultJobState = VaultJobState.FAILED,
    ): MoveInResult {
        // The worker bounds retries by `attempts`: a failure before startAttempt counts too.
        if (reason.retryable && !attempt.started) dao.countAttempt(job.originalMediaId)
        dao.updateJobState(job.originalMediaId, state, reason.name, clock())
        return MoveInResult.Failed(reason, reason.retryable)
    }
}
