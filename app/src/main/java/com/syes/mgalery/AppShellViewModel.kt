package com.syes.mgalery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.syes.mgalery.core.trash.AutoEmptyCoordinator
import com.syes.mgalery.core.ui.AppMessage
import com.syes.mgalery.core.ui.AppMessages
import com.syes.mgalery.core.ui.mayShow
import com.syes.mgalery.domain.model.AppSettings
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.domain.usecase.privacy.LockVeil
import com.syes.mgalery.domain.usecase.privacy.ObserveLockState
import com.syes.mgalery.domain.usecase.settings.ObserveAppSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.stateIn

/**
 * App-wide state for an activity shell: settings (`null` until loaded, keeps the splash up), the
 * on-open auto-empty request, Veil's lock and the app-level messages.
 */
@HiltViewModel
class AppShellViewModel @Inject constructor(
    observeAppSettings: ObserveAppSettings,
    private val autoEmptyCoordinator: AutoEmptyCoordinator,
    observeLockState: ObserveLockState,
    private val lock: LockVeil,
    appMessages: AppMessages,
) : ViewModel() {
    val settings: StateFlow<AppSettings?> = observeAppSettings()
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Veil's lock (Veil Keys has its own gate and never reads it). */
    val lockState: StateFlow<LockState> = observeLockState()

    /** Filtered at delivery with the live lock: no private tag's name while Veil is locked. */
    val messages: Flow<AppMessage> = appMessages.messages
        .filter { it.mayShow(hidePrivate = lockState.value == LockState.LOCKED) }

    /**
     * Set when Veil came back after the grace period and something Veil trashed is still in the bin.
     */
    val autoEmptyRequest: StateFlow<ConsentRequest?> = autoEmptyCoordinator.pending

    fun takeAutoEmptyRequest(): ConsentRequest? = autoEmptyCoordinator.take()

    fun onAutoEmptyResult(granted: Boolean) = autoEmptyCoordinator.onResult(granted)

    fun lockVeil() = lock()
}
