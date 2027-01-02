package com.syes.mgalery.core.sync

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.syes.mgalery.di.ApplicationScope
import com.syes.mgalery.domain.usecase.media.ObserveMediaChanges
import com.syes.mgalery.domain.usecase.media.SyncMedia
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch

/**
 * Registered on `ProcessLifecycleOwner`, so it covers both Veil and Veil Keys: syncs when the app
 * comes to the foreground, then after every MediaStore change (debounced) until it leaves.
 * Leaving stops listening but never cancels a sync halfway: a large first index would otherwise
 * restart its full scan every time the user stepped out (e.g. to grant a permission).
 */
@Singleton
class MediaSyncObserver @Inject constructor(
    private val syncMedia: SyncMedia,
    private val observeMediaChanges: ObserveMediaChanges,
    @ApplicationScope private val scope: CoroutineScope,
) : DefaultLifecycleObserver {

    private val lock = Any()
    private var changesJob: Job? = null
    private val flight = SingleFlight()

    override fun onStart(owner: LifecycleOwner) = start()

    override fun onStop(owner: LifecycleOwner) = stop()

    @OptIn(FlowPreview::class)
    fun start() {
        synchronized(lock) {
            changesJob?.cancel()
            changesJob = scope.launch {
                merge(flowOf(Unit), observeMediaChanges().debounce(CHANGE_DEBOUNCE_MS))
                    .conflate()
                    .collect { requestSync() }
            }
        }
    }

    fun stop() {
        synchronized(lock) {
            changesJob?.cancel()
            changesJob = null
        }
    }

    /**
     * One app-scoped sync at a time, independent of the collector: a request that arrives while one
     * runs (a quick return, a MediaStore change) schedules a single follow-up instead of a parallel
     * sync, because the running one may have started before the change.
     */
    private fun requestSync() {
        if (!flight.request()) return
        // ATOMIC: the body always starts, so the flight can't stay claimed by a coroutine that was
        // cancelled before it ran.
        scope.launch(start = CoroutineStart.ATOMIC) {
            var released = false
            try {
                do {
                    runSync()
                } while (flight.finished().also { if (!it) released = true })
            } finally {
                if (!released) flight.abort()
            }
        }
    }

    private suspend fun runSync() {
        try {
            syncMedia()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The repository logs failures and keeps the last good index; never crash the app scope.
        }
    }

    private companion object {
        const val CHANGE_DEBOUNCE_MS = 500L
    }
}
