package com.syes.mgalery.domain.repository

import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.model.VaultDeleteOutcome
import com.syes.mgalery.domain.model.VaultMoveOutOutcome
import com.syes.mgalery.domain.model.VaultOverview
import kotlinx.coroutines.flow.Flow

interface VaultRepository {
    /**
     * Queues [mediaIds] (MediaStore ids) to be moved into the vault and returns how many NEW jobs
     * were queued: originals already queued or already in the vault are not counted.
     */
    suspend fun enqueueMoveIn(mediaIds: List<Long>): Int

    /**
     * Brings the vault items [vaultIds] (negative ids) back into the public gallery and returns how
     * many were handled. An item whose original was never deleted simply gets its tags and
     * favorite back on it (nothing is written); a secured one is restored in the background
     * (restoring a file again is idempotent). Unknown, non-vault and not restorable ids are not
     * counted. An item whose original is being deleted through a consent dialog still open is
     * [VaultMoveOutOutcome.deferred], not handled. Asking again for an item already restoring
     * gives it a fresh set of attempts.
     */
    suspend fun enqueueMoveOut(vaultIds: List<Long>): VaultMoveOutOutcome

    /**
     * Of [mediaIds] (MediaStore ids), the ones that are indexed ordinary pictures carrying NO
     * private tag right now. Taken before a private tag is assigned, it names the pictures that
     * are about to become private (those already private, e.g. before the vault existed, are not
     * in it).
     */
    suspend fun withoutPrivateTag(mediaIds: List<Long>): List<Long>

    /**
     * Queues the move-out of every vault item whose row has NO private tag and is not being
     * restored yet (SECURED, or ENCRYPTED), so no restore is ever forgotten: one deferred behind
     * an open consent dialog, one a failed tag change left behind, one the tag removal raced with
     * the move-in. Items already RESTORING are only kept moving (the worker is scheduled), their
     * attempts are NEVER reset: only an explicit [enqueueMoveOut] does that. Returns what
     * `enqueueMoveOut` did, so a still deferred item shows up in `deferred`.
     */
    suspend fun reconcile(): VaultMoveOutOutcome

    /**
     * How many vault items carry [tagId] and no other private tag: the items deleting that tag
     * restores out of the vault.
     */
    suspend fun restoredIfTagDeleted(tagId: Long): Int

    /**
     * The user's explicit "try again": every restore that used up its attempts gets a fresh set
     * (the one place besides [enqueueMoveOut] that may do that). Returns what `enqueueMoveOut` did.
     */
    suspend fun retryStalledRestores(): VaultMoveOutOutcome

    /**
     * PERMANENTLY deletes the vault items [vaultIds] (negative ids): encrypted file and thumbnail,
     * index row, tags and favorite. No undo and no bin. Only SECURED items can go; one still being
     * secured (ENCRYPTED, its original not yet deleted) or being restored is refused as `busy` and
     * left untouched. Needs the vault gate open (`locked` otherwise). Unknown ids are ignored
     * (already deleted), so a repeated call is harmless. The caller must have asked the user.
     */
    suspend fun deleteItems(vaultIds: List<Long>): VaultDeleteOutcome

    /** Runs the vault worker again when work is pending (after the location permission grant). */
    suspend fun resumePending()

    fun observeOverview(): Flow<VaultOverview>

    /**
     * The consent request that deletes the ORIGINALS of encrypted items (kind
     * `ConsentKind.VAULT_ORIGINALS`), at most 500 per request; null when nothing needs deleting.
     * Items whose original is already gone, or is another photo now, are secured right here and
     * never part of the request.
     */
    suspend fun requestOriginalsDelete(): ConsentRequest?

    /**
     * Secures the encrypted items whose original is already gone or is another photo, WITHOUT a
     * request (nothing to ask the user); returns how many became SECURED.
     */
    suspend fun secureVanishedOriginals(): Int

    /**
     * Finishes [request] with the user's answer and returns how many items became SECURED. A
     * refusal changes nothing (0); after an approval only items whose original MediaStore really
     * removed are secured, the others stay readable by other apps and encrypted.
     */
    suspend fun completeOriginalsDelete(request: ConsentRequest, granted: Boolean): Int
}
