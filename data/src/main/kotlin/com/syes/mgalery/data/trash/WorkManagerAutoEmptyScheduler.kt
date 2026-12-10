package com.syes.mgalery.data.trash

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.syes.mgalery.domain.repository.AutoEmptyScheduler
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject

internal const val AUTO_EMPTY_WORK = "veil-auto-empty"

/** One unique job: leaving the app again replaces the pending one (spec §5.4 step 1). */
class WorkManagerAutoEmptyScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
) : AutoEmptyScheduler {

    override fun schedule(delayMillis: Long) {
        val request = OneTimeWorkRequestBuilder<AutoEmptyWorker>()
            .setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork(AUTO_EMPTY_WORK, ExistingWorkPolicy.REPLACE, request)
    }

    override fun cancel() {
        WorkManager.getInstance(context).cancelUniqueWork(AUTO_EMPTY_WORK)
    }
}
