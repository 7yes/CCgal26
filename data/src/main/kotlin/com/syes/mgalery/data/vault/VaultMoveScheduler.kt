package com.syes.mgalery.data.vault

/** Starts the one background worker that moves queued originals into the vault. */
interface VaultMoveScheduler {
    /** Makes sure a worker runs (or runs again after the current one) to drain the queue. */
    fun schedule()

    /** [schedule]s only when a QUEUED or RUNNING job exists (a crashed or killed move resumes). */
    suspend fun scheduleIfPending()
}
