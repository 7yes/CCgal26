package com.syes.mgalery.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** `media.volumeName` of every vault row: a pseudo-volume no MediaStore volume can be named. */
const val VAULT_VOLUME = "vault"

/** Where an item stands once its encrypted copy is committed (`vault_item.state`, stored by name). */
enum class VaultItemState {
    /** Encrypted copy committed, the ORIGINAL IS STILL in MediaStore (deleted after consent). */
    ENCRYPTED,

    /** Original deleted; `original*` are NULL (MediaStore ids can be reused after a rebuild). */
    SECURED,

    /** Move-out in progress. */
    RESTORING,
}

/**
 * The post-COMMIT state of a vault item; its `media` row (negative id, [VAULT_VOLUME], `isVault`)
 * carries what queries need, this row the storage and restore details. Removed with the media row.
 * [fileName] / [thumbName] are the random 128-bit hex names from `VaultStorage`; [metaBlob] is
 * the encrypted metadata, opaque here.
 *
 * An ENCRYPTED item hides its original only while the original's id AND fingerprint match
 * [originalMediaId] / [originalFingerprint]: an original another app edits after the commit (its
 * fingerprint changes) shows again as an ordinary photo with its private tags. The mover must
 * always set [originalFingerprint]: an ENCRYPTED item with a NULL fingerprint hides nothing.
 */
@Entity(
    tableName = "vault_item",
    foreignKeys = [
        ForeignKey(
            entity = MediaEntity::class,
            parentColumns = ["id"],
            childColumns = ["mediaId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["originalMediaId"])],
)
class VaultItemEntity(
    @PrimaryKey val mediaId: Long,
    val state: VaultItemState,
    val originalMediaId: Long?,
    val originalUri: String?,
    val originalVolume: String?,
    val originalFingerprint: String?,
    val fileName: String,
    val thumbName: String?,
    val metaBlob: ByteArray,
    val createdAt: Long,
    val lastError: String? = null,
    /**
     * The pending MediaStore row of a move-out in flight (stored right after the insert, before a
     * byte is written), so a resume can delete it. NULL when none.
     */
    val restoreUri: String? = null,
    /** Failed move-out attempts, bounded by [VAULT_MAX_ATTEMPTS] in the worker. */
    @ColumnInfo(defaultValue = "0") val restoreAttempts: Int = 0,
)

/** Attempts (move-in and move-out) a retryable failure is given before the item is left alone. */
const val VAULT_MAX_ATTEMPTS = 5

/** Where a move-in job stands before its encrypted copy is committed. */
enum class VaultJobState { QUEUED, RUNNING, FAILED }

/**
 * The PRE-commit journal of a move-in: an item in flight has no `media` row yet, so it cannot live
 * in `vault_item`. The journal only remembers WHICH ids and names were allocated; a RUNNING job
 * (e.g. after a process death) restarts from scratch: its tmp files are deleted and the copy is
 * redone. No foreign key: the original's row may be dropped by the sync meanwhile.
 *
 * [vaultId] is the negative id allocated up front (the cipher binds ciphertext to it).
 * [tmpNames] are the tmp file names in use, comma-separated, so the storage sweep protects them.
 */
@Entity(tableName = "vault_job", indices = [Index(value = ["vaultId"], unique = true)])
data class VaultJobEntity(
    @PrimaryKey val originalMediaId: Long,
    val vaultId: Long,
    val state: VaultJobState,
    val fileName: String,
    val thumbName: String,
    val tmpNames: String?,
    @ColumnInfo(defaultValue = "0") val attempts: Int = 0,
    val lastError: String? = null,
    val updatedAt: Long,
)

/** What the caller allocates (names, with `VaultStorage`) for one original to move in. */
data class VaultJobSeed(val originalMediaId: Long, val fileName: String, val thumbName: String)

/**
 * The lowest vault id ever allocated: ids are never reused (share grants, image-cache keys and
 * saved selections are keyed by id), even after the lowest item is deleted. One row, id [ROW_ID];
 * absent means nothing was allocated yet.
 */
@Entity(tableName = "vault_sequence")
data class VaultSequenceEntity(@PrimaryKey val id: Int = ROW_ID, val lastId: Long) {
    companion object {
        const val ROW_ID = 1
    }
}

/**
 * Outcome of `VaultDao.cancelEncrypted`: [applied] is false when nothing changed (the item is not
 * ENCRYPTED, or its original is no longer in the index); otherwise the caller deletes the files
 * named [fileName] and [thumbName].
 */
data class CancelResult(
    val applied: Boolean,
    val fileName: String? = null,
    val thumbName: String? = null,
    /** `finishRestore` only: the vault row carries a private tag, nothing was applied. */
    val reSecure: Boolean = false,
) {
    companion object {
        val NOT_APPLICABLE = CancelResult(applied = false)
        val RE_SECURE = CancelResult(applied = false, reSecure = true)
    }
}

/** Outcome of `VaultDao.deleteSecuredItem`: [result], and the files to delete once it is DELETED. */
data class ItemDeletion(
    val result: Result,
    val fileName: String? = null,
    val thumbName: String? = null,
) {
    enum class Result {
        /** The rows are gone; the caller deletes the named files. */
        DELETED,

        /** ENCRYPTED (its original is still readable elsewhere) or RESTORING: nothing changed. */
        BUSY,

        /** No such item (already deleted): nothing changed. */
        MISSING,
    }

    companion object {
        val BUSY = ItemDeletion(Result.BUSY)
        val MISSING = ItemDeletion(Result.MISSING)
    }
}

/** Every count of the vault overview, read in ONE query so they are always consistent. */
data class VaultCounts(
    val queued: Int,
    val running: Int,
    val failed: Int,
    val encrypted: Int,
    val restoring: Int,
    val secured: Int,
    /** QUEUED jobs waiting for the location permission (a subset of [queued]). */
    val needsLocation: Int = 0,
    /** RESTORING items out of attempts (a subset of [restoring]). */
    val stalledRestores: Int = 0,
)

/** Outcome of `VaultDao.beginRestore`. */
enum class RestoreStart {
    /** No such item, or nothing to restore. Nothing changed. */
    NOT_ELIGIBLE,

    /** ENCRYPTED and its original is still indexed: use `cancelEncrypted`, no file is written. */
    USE_CANCEL,

    /** The item is now RESTORING: write the file out. */
    STARTED,

    /** Already RESTORING (e.g. after a crash): resume the move-out. */
    ALREADY_RESTORING,
}

/** Outcome of `VaultDao.commitMoveIn`. */
enum class MoveInCommit {
    /** The vault row, its tags, favorite and item were written and the job removed. */
    COMMITTED,

    /** An item with this vault id already exists (a repeated commit): nothing changed. */
    ALREADY_COMMITTED,

    /** The original's row is gone or has another fingerprint: nothing changed. */
    ORIGINAL_GONE,

    /** No journal job for this original and vault id (cancelled): nothing changed. */
    JOB_MISSING,
}
