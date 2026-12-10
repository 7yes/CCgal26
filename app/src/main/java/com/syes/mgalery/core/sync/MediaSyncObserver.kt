package com.syes.mgalery.core.sync

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.syes.mgalery.di.ApplicationScope
import com.syes.mgalery.domain.usecase.media.ObserveMediaChanges
import com.syes.mgalery.domain.usecase.media.SyncMedia
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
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

    private var changesJob: Job? = null

    override fun onStart(owner: LifecycleOwner) = start()

    override fun onStop(owner: LifecycleOwner) = stop()

    @OptIn(FlowPreview::class)
    fun start() {
        changesJob?.cancel()
        changesJob = scope.launch {
            merge(flowOf(Unit), observeMediaChanges().debounce(CHANGE_DEBOUNCE_MS))
                .conflate()
                // Each sync is its own app-scoped job: cancelling this collector doesn't cancel it.
                // syncMedia never throws: failures keep the last good index.
                .collect { scope.launch { syncMedia() }.join() }
        }
    }

    fun stop() {
        changesJob?.cancel()
        changesJob = null
    }

    private companion object {
        const val CHANGE_DEBOUNCE_MS = 500L
    }
}
