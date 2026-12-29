package com.syes.mgalery.data.vault

import com.syes.mgalery.domain.model.VaultMoveOutOutcome

/**
 * What the vault worker runs at the end of every pass: queues the move-out of vault items that
 * lost their private tag, so none is forgotten (see `VaultRepository.reconcile`).
 */
fun interface VaultReconciler {
    suspend fun reconcile(): VaultMoveOutOutcome
}

/** Starts the one background worker that moves queued originals into the vault. */
interface VaultMoveScheduler {
    /** Makes sure a worker runs (or runs again after the current one) to drain the queue. */
    fun schedule()

    /** [schedule]s only when a QUEUED or RUNNING job exists (a crashed or killed move resumes). */
    suspend fun scheduleIfPending()
}
