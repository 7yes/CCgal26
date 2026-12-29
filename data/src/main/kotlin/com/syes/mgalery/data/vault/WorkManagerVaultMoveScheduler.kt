package com.syes.mgalery.data.vault

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import com.syes.mgalery.data.db.VaultDao
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject

internal const val VAULT_MOVE_WORK = "vault-moves"
internal const val VAULT_BACKOFF_SECONDS = 30L

/**
 * One unique chain of workers. APPEND_OR_REPLACE: a worker about to finish must not swallow a job
 * enqueued a moment later (the new request waits behind it and runs right after), and a failed or
 * cancelled predecessor is replaced instead of blocking the chain forever. The recovery path
 * ([scheduleIfPending], every process start) uses KEEP instead: with work already queued or running
 * a new request would only pile up behind it.
 */
class WorkManagerVaultMoveScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: VaultDao,
) : VaultMoveScheduler {

    override fun schedule() = enqueue(ExistingWorkPolicy.APPEND_OR_REPLACE)

    private fun enqueue(policy: ExistingWorkPolicy) {
        val request = OneTimeWorkRequestBuilder<VaultMoveWorker>()
            .setConstraints(Constraints.Builder().setRequiresStorageNotLow(true).build())
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, VAULT_BACKOFF_SECONDS, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork(VAULT_MOVE_WORK, policy, request)
    }

    override suspend fun scheduleIfPending() {
        // A job a crash left RUNNING at the attempt limit is FAILED now, not re-encrypted again.
        dao.failExhaustedRunning(System.currentTimeMillis())
        if (dao.hasRunnableJobs()) enqueue(ExistingWorkPolicy.KEEP)
    }
}
