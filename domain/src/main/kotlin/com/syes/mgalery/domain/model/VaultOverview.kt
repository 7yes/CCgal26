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
) {
    /** Work the app is doing or will do on its own. */
    val inProgress: Int get() = queued + running + restoring

    /** Work that waits for the user: failed jobs and originals still to be deleted. */
    val needsAttention: Int get() = failed + awaitingOriginalDelete

    companion object {
        val EMPTY = VaultOverview(0, 0, 0, 0, 0, 0)
    }
}
