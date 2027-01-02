package com.syes.mgalery.core.trash

import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.syes.mgalery.di.ApplicationScope
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.usecase.trash.CompleteConsent
import com.syes.mgalery.domain.usecase.trash.OnAppBackgrounded
import com.syes.mgalery.domain.usecase.trash.OnAppForegrounded
import com.syes.mgalery.domain.usecase.trash.RequestAutoEmpty
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.launch

/**
 * Registered on `ProcessLifecycleOwner`, so it covers Veil and Veil Keys (spec §5.4). Leaving starts
 * the 5-minute grace period; coming back cancels it or, once it has passed, publishes an auto-empty
 * request in [pending] for the visible activity to launch. Transitions are handled one at a time,
 * in order, so a quick leave-and-return can't race.
 */
@Singleton
class AutoEmptyCoordinator @Inject constructor(
    private val onAppBackgrounded: OnAppBackgrounded,
    private val onAppForegrounded: OnAppForegrounded,
    private val requestAutoEmpty: RequestAutoEmpty,
    private val completeConsent: CompleteConsent,
    @ApplicationScope private val scope: CoroutineScope,
) : DefaultLifecycleObserver {

    /** true = came to the foreground, false = left it. */
    private val transitions = Channel<Boolean>(Channel.UNLIMITED)
    private val _pending = MutableStateFlow<ConsentRequest?>(null)

    /**
     * Guards [foreground] together with publishing to [_pending]: leaving (main thread) must not
     * land between [checkOnOpen]'s check and its publish (background), or a stale request would
     * wait for the next return.
     */
    private val lock = Any()
    private var foreground = false

    /** Main thread only ([take] and [onResult] are called from composition). */
    private var inFlight: ConsentRequest? = null

    /** An auto-empty delete waiting for the visible activity to launch it. */
    val pending: StateFlow<ConsentRequest?> = _pending.asStateFlow()

    init {
        scope.launch {
            for (cameBack in transitions) {
                try {
                    if (cameBack) checkOnOpen() else onAppBackgrounded()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Auto-empty bookkeeping failed", e)
                }
            }
        }
    }

    override fun onStart(owner: LifecycleOwner) = onForeground()

    override fun onStop(owner: LifecycleOwner) = onBackground()

    fun onForeground() {
        synchronized(lock) { foreground = true }
        transitions.trySend(true)
    }

    fun onBackground() {
        synchronized(lock) {
            foreground = false
            // Nobody launched it; leaving restarts the grace period anyway.
            _pending.value = null
        }
        transitions.trySend(false)
    }

    /** Hands the pending request to exactly one launcher (two activities can be started at once). */
    fun take(): ConsentRequest? = _pending.getAndUpdate { null }?.also { inFlight = it }

    fun onResult(granted: Boolean) {
        val request = inFlight ?: return
        inFlight = null
        scope.launch { completeConsent(request, granted) }
    }

    private suspend fun checkOnOpen() {
        if (!onAppForegrounded()) return
        val request = requestAutoEmpty()
        // The user may have left again while MediaStore was being re-read.
        synchronized(lock) { if (foreground) _pending.value = request }
    }

    private companion object {
        const val TAG = "AutoEmptyCoordinator"
    }
}
