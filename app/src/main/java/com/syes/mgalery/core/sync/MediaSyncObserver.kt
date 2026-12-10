package com.syes.mgalery.core.sync

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.syes.mgalery.domain.usecase.media.ObserveMediaChanges
import com.syes.mgalery.domain.usecase.media.SyncMedia
import javax.inject.Inject
import javax.inject.Singleton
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
 */
@Singleton
class MediaSyncObserver @Inject constructor(
    private val syncMedia: SyncMedia,
    private val observeMediaChanges: ObserveMediaChanges,
) : DefaultLifecycleObserver {

    private var job: Job? = null

    @OptIn(FlowPreview::class)
    override fun onStart(owner: LifecycleOwner) {
        job?.cancel()
        job = owner.lifecycleScope.launch {
            merge(flowOf(Unit), observeMediaChanges().debounce(CHANGE_DEBOUNCE_MS))
                .conflate()
                .collect { syncMedia() } // never throws: failures keep the last good index
        }
    }

    override fun onStop(owner: LifecycleOwner) {
        job?.cancel()
        job = null
    }

    private companion object {
        const val CHANGE_DEBOUNCE_MS = 500L
    }
}
