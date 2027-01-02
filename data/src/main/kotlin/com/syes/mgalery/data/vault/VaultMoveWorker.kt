package com.syes.mgalery.data.vault

import android.content.Context
import android.content.pm.ServiceInfo
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.syes.mgalery.data.db.VAULT_MAX_ATTEMPTS
import com.syes.mgalery.data.db.VaultDao
import com.syes.mgalery.data.db.VaultJobState
import com.syes.mgalery.data.trash.SilentConsentSender
import com.syes.mgalery.domain.repository.MediaAccessRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext

/** What one [VaultWorkSource.runNext] did. */
internal enum class WorkStep {
    /** Nothing left in this source. */
    NONE,

    /** Finished with the item (committed, skipped, or a permanent failure left for the UI). */
    DONE,

    /** Failed in a way worth retrying later; this run does not touch it again. */
    RETRY_LATER,

    /** The worker was asked to stop; the item is back to QUEUED. */
    STOPPED,

    /**
     * The location permission is missing (or was revoked mid-run): no move-in can succeed. The
     * jobs stay QUEUED with their reason and the pass goes on without them; no retry is asked.
     */
    NEEDS_LOCATION,
}

/**
 * One kind of background work of the vault worker (move-in today; move-out joins the list in
 * `VaultMoveWorker.sources`). A source is created per run and remembers what it already handled.
 */
internal interface VaultWorkSource {
    /** True for the source whose notification says "Restoring" instead of "Securing". */
    val restoring: Boolean

    /** Items this run still has to handle. */
    suspend fun remaining(): Int

    suspend fun runNext(shouldContinue: () -> Boolean): WorkStep
}

/** Moves the journal's QUEUED jobs (and RUNNING ones a crash left) into the vault, oldest first. */
internal class MoveInSource(
    private val dao: VaultDao,
    private val mover: VaultMover,
    private val clock: () -> Long = System::currentTimeMillis,
) : VaultWorkSource {
    private val handled = HashSet<Long>()

    override val restoring = false

    private suspend fun pending() = dao.runnableJobs().filter { it.originalMediaId !in handled }

    override suspend fun remaining(): Int = pending().size

    override suspend fun runNext(shouldContinue: () -> Boolean): WorkStep {
        val job = pending().firstOrNull() ?: return WorkStep.NONE
        val id = job.originalMediaId
        // Never twice in one run: a retry waits for the next run (WorkManager's backoff).
        handled += id
        return when (val result = mover.moveIn(id, shouldContinue)) {
            is MoveInResult.Committed, MoveInResult.Skipped -> WorkStep.DONE
            MoveInResult.Stopped -> WorkStep.STOPPED
            is MoveInResult.Failed -> afterFailure(id, result)
        }
    }

    private suspend fun afterFailure(id: Long, failed: MoveInResult.Failed): WorkStep {
        if (failed.reason == MoveFailure.LOCATION_ACCESS_NEEDED) return WorkStep.NEEDS_LOCATION
        // Permanent: stays FAILED for the UI.
        if (!failed.retryable) return WorkStep.DONE
        val attempts = dao.job(id)?.attempts ?: return WorkStep.DONE
        return if (attempts < VaultMoveWorker.MAX_ATTEMPTS) {
            dao.updateJobState(id, VaultJobState.QUEUED, failed.reason.name, clock())
            WorkStep.RETRY_LATER
        } else {
            dao.updateJobState(id, VaultJobState.FAILED, failed.reason.name, clock())
            WorkStep.DONE
        }
    }
}

/**
 * Restores the RESTORING items (oldest first) that are still under [VAULT_MAX_ATTEMPTS]. A failed
 * item stays RESTORING with its `lastError` (the mover counted the attempt); it is retried by the
 * next run (WorkManager's backoff) while attempts remain.
 */
internal class MoveOutSource(private val dao: VaultDao, private val mover: VaultMover) :
    VaultWorkSource {
    private val handled = HashSet<Long>()

    override val restoring = true

    private suspend fun pending() =
        dao.runnableRestores(VaultMoveWorker.MAX_ATTEMPTS).filter { it.mediaId !in handled }

    override suspend fun remaining(): Int = pending().size

    override suspend fun runNext(shouldContinue: () -> Boolean): WorkStep {
        val item = pending().firstOrNull() ?: return WorkStep.NONE
        val id = item.mediaId
        handled += id
        return when (val result = mover.moveOut(id, shouldContinue)) {
            is MoveOutResult.Restored, MoveOutResult.Skipped, MoveOutResult.ReSecured ->
                WorkStep.DONE

            MoveOutResult.Stopped -> WorkStep.STOPPED

            is MoveOutResult.Failed -> {
                val attempts = dao.item(id)?.restoreAttempts ?: return WorkStep.DONE
                if (result.retryable && attempts < VaultMoveWorker.MAX_ATTEMPTS) {
                    WorkStep.RETRY_LATER
                } else {
                    WorkStep.DONE
                }
            }
        }
    }
}

/**
 * Drains the vault journal in the foreground (type dataSync, one low-importance notification, no
 * permission request). Every iteration re-reads the journal, so jobs enqueued meanwhile are picked
 * up. A retryable failure is retried by WorkManager's backoff up to [MAX_ATTEMPTS] attempts per job,
 * then the job stays FAILED; permanent failures stay FAILED at once. A stop (constraint lost,
 * system) interrupts the encryption promptly and leaves the job QUEUED.
 */
@HiltWorker
class VaultMoveWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val dao: VaultDao,
    private val mover: VaultMover,
    private val originals: VaultOriginals,
    private val sender: SilentConsentSender,
    private val access: MediaAccessRepository,
    private val sweeper: VaultSweeper,
    private val reader: OriginalReader,
    private val reconciler: VaultReconciler,
) : CoroutineWorker(context, params) {

    private val notifications = VaultNotifications(applicationContext)

    /** Needed by expedited work before Android 12; also what [setForeground] shows. */
    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo(
        0,
        0,
        restoring = dao.runnableJobs().isEmpty() &&
            dao.runnableRestores(MAX_ATTEMPTS).isNotEmpty(),
    )

    override suspend fun doWork(): Result {
        // A job a crash left RUNNING at the attempt limit stops re-encrypting at every start.
        dao.failExhaustedRunning(System.currentTimeMillis())
        // Without the location permission no move-in can succeed (only a redacted copy exists):
        // they stay QUEUED (visible in the overview) and this pass neither shows the foreground
        // notification nor asks for a retry. Phase E calls `scheduleIfPending()` once the user
        // grants the permission; the recovery at process start and the next enqueue also re-run it.
        val sources = if (reader.canReadOriginals()) {
            mutableListOf<VaultWorkSource>(MoveInSource(dao, mover), MoveOutSource(dao, mover))
        } else {
            mutableListOf<VaultWorkSource>(MoveOutSource(dao, mover))
        }
        val running = currentCoroutineContext()[Job]
        val shouldContinue = { !isStopped && running?.isActive != false }

        var processed = 0
        var retryLater = false
        var foreground = false
        var restoring = false
        while (true) {
            val counts = sources.map { it.remaining() }
            val remaining = counts.sum()
            if (remaining == 0) break
            val total = processed + remaining
            // The source that runs next decides the title.
            restoring = sources[counts.indexOfFirst { it > 0 }].restoring
            if (foreground) {
                notifications.update(processed, total, restoring)
            } else {
                foreground = enterForeground(processed, total, restoring)
            }

            var step = WorkStep.NONE
            for (source in sources) {
                step = source.runNext(shouldContinue)
                if (step != WorkStep.NONE) break
            }
            when (step) {
                WorkStep.NONE -> break

                WorkStep.STOPPED -> return Result.retry()

                WorkStep.NEEDS_LOCATION -> {
                    sources.removeAll { it is MoveInSource }
                    continue
                }

                WorkStep.RETRY_LATER -> retryLater = true

                WorkStep.DONE -> Unit
            }
            processed++
        }
        if (foreground) notifications.update(processed, processed, restoring)
        // BEFORE the silent deletion: a vault item that ended up without a private tag (the tag
        // came off while its move-in ran, a restore was deferred behind the consent dialog) is
        // never forgotten, and its original must not be deleted only to be restored under a new
        // id (the deletion also skips such items).
        reconcileQuietly()
        deleteOriginalsSilently()
        sweeper.sweepQuietly()
        return if (retryLater) Result.retry() else Result.success()
    }

    /**
     * Only with MANAGE_MEDIA, where the system approves without any UI; otherwise the "Finish
     * securing" banner asks the user (a dialog over another app is never raised). Repeats while
     * a request secures something (a request holds at most 500 originals).
     */
    private suspend fun deleteOriginalsSilently() {
        try {
            // The whole sequence under the lifecycle lock: a move-out must not cancel an item (and
            // delete its encrypted copy) while its original is being deleted.
            originals.withLifecycleLock {
                while (access.canManageMedia()) {
                    val request = originals.requestWithinLock() ?: return@withLifecycleLock
                    if (!sender.send(request)) return@withLifecycleLock
                    if (originals.complete(request, granted = true) == 0) return@withLifecycleLock
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Silent deletion of originals failed (${e.javaClass.simpleName})")
        }
    }

    private suspend fun reconcileQuietly() {
        try {
            reconciler.reconcile()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Vault reconcile failed (${e.javaClass.simpleName})")
        }
    }

    private fun foregroundInfo(done: Int, total: Int, restoring: Boolean = false) = ForegroundInfo(
        VAULT_NOTIFICATION_ID,
        notifications.build(done, total, restoring),
        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
    )

    /** False when the system refuses (e.g. started from the background): the work goes on without. */
    private suspend fun enterForeground(done: Int, total: Int, restoring: Boolean): Boolean = try {
        setForeground(foregroundInfo(done, total, restoring))
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Foreground state refused (${e.javaClass.simpleName}); continuing without it")
        false
    }

    companion object {
        const val MAX_ATTEMPTS = VAULT_MAX_ATTEMPTS
        private const val TAG = "VaultMoveWorker"
    }
}
