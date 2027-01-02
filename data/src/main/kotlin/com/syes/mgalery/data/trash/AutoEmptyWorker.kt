package com.syes.mgalery.data.trash

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.syes.mgalery.domain.repository.AutoEmptyRepository
import com.syes.mgalery.domain.repository.MediaAccessRepository
import com.syes.mgalery.domain.repository.TrashRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * Empties what Veil trashed once the grace period is over (spec §5.4 step 3). Runs only with
 * MANAGE_MEDIA; without it the next open of Veil does the job, so no dialog ever pops over another
 * app. A blocked launch is silent, so the result is re-checked and retried, up to [MAX_ATTEMPTS]
 * runs; after that the next open finishes the job.
 */
@HiltWorker
class AutoEmptyWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val accessRepository: MediaAccessRepository,
    private val trashRepository: TrashRepository,
    private val autoEmptyRepository: AutoEmptyRepository,
    private val sender: SilentConsentSender,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        if (!accessRepository.canManageMedia()) return Result.success()
        // Keeps leftAt: the on-open fallback still empties the bin.
        if (runAttemptCount >= MAX_ATTEMPTS) return Result.success()
        val request = trashRepository.requestAutoEmpty() ?: return finished()
        if (!sender.send(request)) return Result.retry()
        trashRepository.complete(request, granted = true)
        // Something Veil trashed is still there: retry later; the next open covers it too.
        return if (trashRepository.requestAutoEmpty() == null) finished() else Result.retry()
    }

    private suspend fun finished(): Result {
        autoEmptyRepository.clearLeftAt()
        return Result.success()
    }

    private companion object {
        /** A launch the system keeps blocking silently must not retry forever. */
        const val MAX_ATTEMPTS = 3
    }
}
