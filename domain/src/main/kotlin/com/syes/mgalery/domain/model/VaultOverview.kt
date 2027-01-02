package com.syes.mgalery.domain.model

/**
 * How much of the vault is in motion, for progress and attention UI.
 *
 * [queued], [running] and [failed] are move-in jobs that have not committed yet.
 * [awaitingOriginalDelete] counts items whose encrypted copy exists but whose original is still
 * readable by other apps (state ENCRYPTED). [restoring] is move-out in progress and [secured]
 * the finished items.
 */
data class VaultOverview(
    val queued: Int,
    val running: Int,
    val failed: Int,
    val awaitingOriginalDelete: Int,
    val restoring: Int,
    val secured: Int,
    /**
     * Queued moves that wait for the location permission (a subset of [queued]): they run again
     * once the user grants it.
     */
    val needsLocationAccess: Int = 0,
    /**
     * Restores that used up their attempts (a subset of [restoring]): nothing retries them on its
     * own, the item stays in the vault until the user asks again.
     */
    val stalledRestores: Int = 0,
) {
    /** Work the app is doing or will do on its own. */
    val inProgress: Int get() = queued + running + restoring

    /** Work that waits for the user: failed jobs, originals still to be deleted, stalled moves. */
    val needsAttention: Int
        get() = failed + awaitingOriginalDelete + needsLocationAccess + stalledRestores

    companion object {
        val EMPTY = VaultOverview(0, 0, 0, 0, 0, 0)
    }
}

/**
 * What the UI shows about the vault: moves the app is doing now ([securing], [restoring]) and what
 * waits for the user. The two groups never overlap (a move waiting for the location permission is
 * not "securing"; a restore out of attempts is not "restoring").
 */
data class VaultStatus(
    val securing: Int = 0,
    val restoring: Int = 0,
    val needsLocationAccess: Int = 0,
    val failed: Int = 0,
    val awaitingOriginalDelete: Int = 0,
    val stalledRestores: Int = 0,
) {
    /** The app is moving something right now. */
    val busy: Boolean get() = securing + restoring > 0

    val needsAttention: Boolean
        get() = needsLocationAccess + failed + awaitingOriginalDelete + stalledRestores > 0

    companion object {
        val IDLE = VaultStatus()

        fun of(overview: VaultOverview) = VaultStatus(
            securing = maxOf(0, overview.queued - overview.needsLocationAccess) + overview.running,
            restoring = maxOf(0, overview.restoring - overview.stalledRestores),
            needsLocationAccess = overview.needsLocationAccess,
            failed = overview.failed,
            awaitingOriginalDelete = overview.awaitingOriginalDelete,
            stalledRestores = overview.stalledRestores,
        )
    }
}

/**
 * What an `enqueueMoveOut` did: [handled] items were cancelled or queued for restoring, [deferred]
 * were left alone because the deletion of their original is in a consent request still open (try
 * again once it is answered). Whoever asks must not forget [deferred]: the reconcile
 * (`VaultCoordinator.reconcile`) finds the vault items without a private tag and asks again.
 */
data class VaultMoveOutOutcome(val handled: Int, val deferred: Int = 0)

/**
 * What deleting vault items for good did. [deleted] items are gone (encrypted files, thumbnail,
 * index row, tags, favorite); [busy] were refused because they are in flight (still being secured,
 * or being restored): nothing of those changed, the user may try again once the move is over.
 * [locked]: the vault gate was closed, nothing was deleted.
 */
data class VaultDeleteOutcome(
    val deleted: Int,
    val busy: Int = 0,
    val locked: Boolean = false,
    /** Items whose deletion failed unexpectedly (I/O, database): the rest of the call still went. */
    val failed: Int = 0,
) {
    val changedAnything: Boolean get() = deleted > 0

    companion object {
        val LOCKED = VaultDeleteOutcome(deleted = 0, locked = true)
    }
}
