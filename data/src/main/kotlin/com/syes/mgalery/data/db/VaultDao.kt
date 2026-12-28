package com.syes.mgalery.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** The move-in journal (`vault_job`) and the committed items' details (`vault_item`). */
@Dao
abstract class VaultDao {

    /**
     * Journals one job per original in [originals] and returns the new jobs (empty when none).
     * Idempotent: an original that already has a job, is a vault row, or already has a vault item
     * (any state) is skipped, as is a repeated one inside [originals].
     *
     * Vault ids are allocated here, in the same transaction: each is `lowest - 1`, where lowest is
     * the minimum of 0, the persisted `vault_sequence.lastId`, every `media.id` and every
     * `vault_job.vaultId`; `lastId` is then updated. So ids are strictly negative, strictly
     * decreasing and NEVER reused, even after the lowest item or job is deleted (share grants,
     * image-cache keys and saved selections are keyed by id).
     */
    @Transaction
    open suspend fun enqueueMoveIn(originals: List<VaultJobSeed>): List<VaultJobEntity> {
        val fresh = originals.distinctBy {
            it.originalMediaId
        }.filter { canEnqueue(it.originalMediaId) }
        if (fresh.isEmpty()) return emptyList()
        var next = minOf(lowestVaultId(), lastAllocatedId() ?: 0) - 1
        val now = System.currentTimeMillis()
        val jobs = fresh.map { seed ->
            VaultJobEntity(
                originalMediaId = seed.originalMediaId,
                vaultId = next--,
                state = VaultJobState.QUEUED,
                fileName = seed.fileName,
                thumbName = seed.thumbName,
                tmpNames = null,
                updatedAt = now,
            )
        }
        insertJobs(jobs)
        saveSequence(VaultSequenceEntity(lastId = jobs.last().vaultId))
        return jobs
    }

    private suspend fun canEnqueue(originalMediaId: Long) = originalMediaId > 0 &&
        !jobExists(originalMediaId) &&
        !itemExistsForOriginal(originalMediaId) &&
        !isVaultRow(originalMediaId)

    @Query(
        "SELECT MIN(0, COALESCE((SELECT MIN(id) FROM media), 0), " +
            "COALESCE((SELECT MIN(vaultId) FROM vault_job), 0))",
    )
    protected abstract suspend fun lowestVaultId(): Long

    @Query("SELECT EXISTS(SELECT 1 FROM vault_job WHERE originalMediaId = :id)")
    protected abstract suspend fun jobExists(id: Long): Boolean

    // A SECURED item has no original (its fields are NULL); explicit anyway.
    @Query(
        "SELECT EXISTS(SELECT 1 FROM vault_item WHERE originalMediaId = :id AND state != 'SECURED')",
    )
    protected abstract suspend fun itemExistsForOriginal(id: Long): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM media WHERE id = :id AND isVault = 1)")
    protected abstract suspend fun isVaultRow(id: Long): Boolean

    @Insert(onConflict = OnConflictStrategy.ABORT)
    protected abstract suspend fun insertJobs(jobs: List<VaultJobEntity>)

    // --- Jobs

    @Insert(onConflict = OnConflictStrategy.ABORT)
    abstract suspend fun insertJob(job: VaultJobEntity)

    @Query("SELECT * FROM vault_job ORDER BY vaultId DESC")
    abstract suspend fun jobs(): List<VaultJobEntity>

    @Query("SELECT * FROM vault_job WHERE originalMediaId = :originalMediaId")
    abstract suspend fun job(originalMediaId: Long): VaultJobEntity?

    @Query("SELECT * FROM vault_job WHERE state = :state ORDER BY vaultId DESC")
    abstract suspend fun jobsByState(state: VaultJobState): List<VaultJobEntity>

    @Query("SELECT * FROM vault_job WHERE state = :state ORDER BY vaultId DESC")
    abstract fun observeJobsByState(state: VaultJobState): Flow<List<VaultJobEntity>>

    @Query("SELECT COUNT(*) FROM vault_job WHERE state = :state")
    abstract fun countJobsByState(state: VaultJobState): Flow<Int>

    @Query("SELECT * FROM vault_job WHERE tmpNames IS NOT NULL AND tmpNames != ''")
    abstract suspend fun jobsWithTmp(): List<VaultJobEntity>

    @Query(
        "UPDATE vault_job SET state = :state, lastError = :lastError, updatedAt = :now " +
            "WHERE originalMediaId = :originalMediaId",
    )
    abstract suspend fun updateJobState(
        originalMediaId: Long,
        state: VaultJobState,
        lastError: String? = null,
        now: Long,
    )

    /** A (re)start: RUNNING, one more attempt, and the tmp files this attempt writes. */
    @Query(
        "UPDATE vault_job SET state = 'RUNNING', attempts = attempts + 1, tmpNames = :tmpNames, " +
            "lastError = NULL, updatedAt = :now WHERE originalMediaId = :originalMediaId",
    )
    abstract suspend fun startAttempt(originalMediaId: Long, tmpNames: String?, now: Long)

    @Query("DELETE FROM vault_job WHERE originalMediaId = :originalMediaId")
    abstract suspend fun deleteJob(originalMediaId: Long)

    // --- Items

    /** Needs the item's `media` row to exist (foreign key). */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    abstract suspend fun insertItem(item: VaultItemEntity)

    @Query("SELECT * FROM vault_item WHERE mediaId = :mediaId")
    abstract suspend fun item(mediaId: Long): VaultItemEntity?

    @Query("SELECT * FROM vault_item WHERE state = :state ORDER BY mediaId DESC")
    abstract suspend fun itemsByState(state: VaultItemState): List<VaultItemEntity>

    @Query("SELECT COUNT(*) FROM vault_item WHERE state = :state")
    abstract fun countByState(state: VaultItemState): Flow<Int>

    /**
     * Moves the item to [state]. SECURED also nulls the original fields, so no stale original id
     * can linger (MediaStore ids can be reused after a rebuild).
     */
    @Query(
        "UPDATE vault_item SET state = :state, " +
            "originalMediaId = CASE WHEN :state = 'SECURED' THEN NULL ELSE originalMediaId END, " +
            "originalUri = CASE WHEN :state = 'SECURED' THEN NULL ELSE originalUri END, " +
            "originalVolume = CASE WHEN :state = 'SECURED' THEN NULL ELSE originalVolume END, " +
            "originalFingerprint = " +
            "CASE WHEN :state = 'SECURED' THEN NULL ELSE originalFingerprint END " +
            "WHERE mediaId = :mediaId",
    )
    internal abstract suspend fun updateItemState(mediaId: Long, state: VaultItemState)

    /**
     * LOW-LEVEL: forgets the original and marks the item SECURED, nothing else. Callers outside
     * this DAO must use [completeOriginalRemoval], which also removes the original's row and
     * carried tags in the same transaction.
     */
    @Query(
        "UPDATE vault_item SET state = 'SECURED', originalMediaId = NULL, originalUri = NULL, " +
            "originalVolume = NULL, originalFingerprint = NULL WHERE mediaId = :mediaId",
    )
    internal abstract suspend fun clearOriginal(mediaId: Long)

    @Query("DELETE FROM vault_item WHERE mediaId = :mediaId")
    abstract suspend fun deleteItem(mediaId: Long)

    /**
     * Deletes every `carried_tags` row for [fingerprint], on every volume. The move pipeline calls
     * it at commit and at move-out, so a restored file never inherits a tag by fingerprint.
     */
    @Query("DELETE FROM carried_tags WHERE fingerprint = :fingerprint")
    abstract suspend fun forgetCarriedTags(fingerprint: String)

    /**
     * The ORIGINAL of an ENCRYPTED item is gone from MediaStore (deleted with consent): the ONLY
     * way to move the item on to SECURED. In one transaction it deletes the original's `media`
     * row (its tags and favorite cascade) unless that id now holds another photo (a different
     * fingerprint), forgets the `carried_tags` of the original's fingerprint, and clears the item's
     * original fields. Run alone, [clearOriginal] would stop hiding the original (a duplicate) and
     * the sync's later drop would carry its private tags by fingerprint, so a restored file would
     * inherit them. Idempotent; a no-op when no ENCRYPTED item has this original.
     *
     * `forgetCarriedTags` is deliberately NOT scoped to the volume: private carries match by
     * fingerprint on any volume, and equal fingerprints mean "the same photo" by design. An
     * unrelated look-alike's carried private tag with the same fingerprint is dropped too: an
     * accepted limitation.
     */
    @Transaction
    open suspend fun completeOriginalRemoval(originalMediaId: Long) {
        val item = encryptedItemOf(originalMediaId) ?: return
        val fingerprint = item.originalFingerprint
        if (fingerprint != null) {
            deleteOriginalRow(originalMediaId, fingerprint)
            forgetCarriedTags(fingerprint)
        }
        clearOriginal(item.mediaId)
    }

    /**
     * The move-out of an ENCRYPTED item whose original was NEVER deleted (the user refused the
     * deletion): no file is written, the original simply stays. In one transaction the original
     * row takes the vault row's CURRENT tags (replacing its own) and favorite, then the vault
     * `media` row is deleted (the item cascades). The caller deletes the returned files.
     *
     * Not applicable (nothing changes) when the item is not ENCRYPTED, does not exist, or its
     * original is no longer indexed under the same fingerprint; the caller then does the regular
     * move-out.
     */
    @Transaction
    open suspend fun cancelEncrypted(vaultId: Long): CancelResult {
        val item = item(vaultId) ?: return CancelResult.NOT_APPLICABLE
        val originalId = item.originalMediaId
        val fingerprint = item.originalFingerprint
        if (item.state != VaultItemState.ENCRYPTED || originalId == null || fingerprint == null ||
            !originalIndexed(originalId, fingerprint)
        ) {
            return CancelResult.NOT_APPLICABLE
        }
        clearTagsOf(originalId)
        copyTags(from = vaultId, to = originalId)
        clearFavorite(originalId)
        copyFavorite(from = vaultId, to = originalId)
        deleteMediaRow(vaultId)
        return CancelResult(applied = true, fileName = item.fileName, thumbName = item.thumbName)
    }

    /**
     * Starts a move-out (the only public way to reach RESTORING, so the original can never turn
     * visible or a tag donor again behind the vault's back). ENCRYPTED with its original still
     * indexed: [RestoreStart.USE_CANCEL], nothing changes, call [cancelEncrypted]. SECURED, or
     * ENCRYPTED whose original is gone or another photo: RESTORING, [RestoreStart.STARTED].
     * Already RESTORING: [RestoreStart.ALREADY_RESTORING], so a crashed move-out can resume.
     * No such item: [RestoreStart.NOT_ELIGIBLE].
     */
    @Transaction
    open suspend fun beginRestore(vaultId: Long): RestoreStart {
        val item = item(vaultId) ?: return RestoreStart.NOT_ELIGIBLE
        return when (item.state) {
            VaultItemState.RESTORING -> RestoreStart.ALREADY_RESTORING

            VaultItemState.SECURED -> {
                updateItemState(vaultId, VaultItemState.RESTORING)
                RestoreStart.STARTED
            }

            VaultItemState.ENCRYPTED -> {
                val originalId = item.originalMediaId
                val fingerprint = item.originalFingerprint
                if (originalId != null && fingerprint != null &&
                    originalIndexed(originalId, fingerprint)
                ) {
                    RestoreStart.USE_CANCEL
                } else {
                    updateItemState(vaultId, VaultItemState.RESTORING)
                    RestoreStart.STARTED
                }
            }
        }
    }

    /**
     * The DAO side of a move-out, after the file was written out and MediaStore (then the sync)
     * indexed it as [newMediaId]. In one transaction, for a RESTORING item: the vault row's
     * REGULAR tags and favorite go onto the new row; none of its private tags do (the move-out
     * happens because the last private tag is gone, and a private tag the sync already gave the
     * new row by fingerprint is removed again); the carried tags of the new row's and the vault
     * row's fingerprint are forgotten; the vault `media` row is deleted (the item cascades). The
     * returned names are the files the caller deletes. Not applicable (nothing changes) when the
     * item is not RESTORING or [newMediaId] is not an indexed MediaStore row.
     */
    @Transaction
    open suspend fun finishRestore(vaultId: Long, newMediaId: Long): CancelResult {
        val item = item(vaultId)
        if (item == null || item.state != VaultItemState.RESTORING || newMediaId <= 0 ||
            !isOrdinaryRow(newMediaId)
        ) {
            return CancelResult.NOT_APPLICABLE
        }
        removePrivateTagsOfFrom(from = vaultId, to = newMediaId)
        copyRegularTags(from = vaultId, to = newMediaId)
        copyFavoriteIfAbsent(from = vaultId, to = newMediaId)
        fingerprintOf(newMediaId)?.let { forgetCarriedTags(it) }
        fingerprintOf(vaultId)?.let { forgetCarriedTags(it) }
        deleteMediaRow(vaultId)
        return CancelResult(applied = true, fileName = item.fileName, thumbName = item.thumbName)
    }

    @Query("SELECT EXISTS(SELECT 1 FROM media WHERE id = :id AND isVault = 0)")
    protected abstract suspend fun isOrdinaryRow(id: Long): Boolean

    @Query("SELECT fingerprint FROM media WHERE id = :id")
    protected abstract suspend fun fingerprintOf(id: Long): String?

    @Query(
        "DELETE FROM media_tags WHERE mediaId = :to AND tagId IN " +
            "(SELECT mt.tagId FROM media_tags mt JOIN tags t ON t.id = mt.tagId WHERE mt.mediaId = :from AND t.isPrivate = 1)",
    )
    protected abstract suspend fun removePrivateTagsOfFrom(from: Long, to: Long)

    @Query(
        "INSERT OR IGNORE INTO media_tags (mediaId, tagId) SELECT :to, mt.tagId " +
            "FROM media_tags mt JOIN tags t ON t.id = mt.tagId WHERE mt.mediaId = :from AND t.isPrivate = 0",
    )
    protected abstract suspend fun copyRegularTags(from: Long, to: Long)

    @Query(
        "INSERT OR IGNORE INTO favorites (mediaId, addedAt) SELECT :to, addedAt FROM favorites " +
            "WHERE mediaId = :from",
    )
    protected abstract suspend fun copyFavoriteIfAbsent(from: Long, to: Long)

    @Query("SELECT * FROM vault_item WHERE state = 'ENCRYPTED' AND originalMediaId = :id")
    protected abstract suspend fun encryptedItemOf(id: Long): VaultItemEntity?

    @Query("DELETE FROM media WHERE id = :id AND isVault = 0 AND fingerprint = :fingerprint")
    protected abstract suspend fun deleteOriginalRow(id: Long, fingerprint: String)

    @Query(
        "SELECT EXISTS(SELECT 1 FROM media WHERE id = :id AND isVault = 0 " +
            "AND fingerprint = :fingerprint)",
    )
    protected abstract suspend fun originalIndexed(id: Long, fingerprint: String): Boolean

    @Query("DELETE FROM media_tags WHERE mediaId = :id")
    protected abstract suspend fun clearTagsOf(id: Long)

    @Query(
        "INSERT INTO media_tags (mediaId, tagId) SELECT :to, tagId FROM media_tags " +
            "WHERE mediaId = :from",
    )
    protected abstract suspend fun copyTags(from: Long, to: Long)

    @Query("DELETE FROM favorites WHERE mediaId = :id")
    protected abstract suspend fun clearFavorite(id: Long)

    @Query(
        "INSERT INTO favorites (mediaId, addedAt) SELECT :to, addedAt FROM favorites " +
            "WHERE mediaId = :from",
    )
    protected abstract suspend fun copyFavorite(from: Long, to: Long)

    @Query("DELETE FROM media WHERE id = :id")
    protected abstract suspend fun deleteMediaRow(id: Long)

    /** All six overview counts in ONE row: consistent by construction. */
    @Query(
        "SELECT (SELECT COUNT(*) FROM vault_job WHERE state = 'QUEUED') AS queued, " +
            "(SELECT COUNT(*) FROM vault_job WHERE state = 'RUNNING') AS running, " +
            "(SELECT COUNT(*) FROM vault_job WHERE state = 'FAILED') AS failed, " +
            "(SELECT COUNT(*) FROM vault_item WHERE state = 'ENCRYPTED') AS encrypted, " +
            "(SELECT COUNT(*) FROM vault_item WHERE state = 'RESTORING') AS restoring, " +
            "(SELECT COUNT(*) FROM vault_item WHERE state = 'SECURED') AS secured",
    )
    abstract fun overviewCounts(): Flow<VaultCounts>

    @Query("SELECT lastId FROM vault_sequence WHERE id = 1")
    protected abstract suspend fun lastAllocatedId(): Long?

    @Upsert
    protected abstract suspend fun saveSequence(sequence: VaultSequenceEntity)

    // --- Names `VaultStorage.sweep` must keep: committed items and jobs in flight.

    @Query("SELECT fileName FROM vault_item UNION SELECT fileName FROM vault_job")
    protected abstract suspend fun fileNameList(): List<String>

    @Query(
        "SELECT thumbName FROM vault_item WHERE thumbName IS NOT NULL " +
            "UNION SELECT thumbName FROM vault_job",
    )
    protected abstract suspend fun thumbNameList(): List<String>

    @Query("SELECT tmpNames FROM vault_job WHERE tmpNames IS NOT NULL")
    protected abstract suspend fun tmpNameLists(): List<String>

    suspend fun fileNames(): Set<String> = fileNameList().toSet()

    suspend fun thumbNames(): Set<String> = thumbNameList().toSet()

    /** Tmp file names of the journal's jobs (the comma lists split). */
    suspend fun knownTmpNames(): Set<String> =
        tmpNameLists().flatMap { it.split(',') }.filter { it.isNotEmpty() }.toSet()
}
