package com.syes.mgalery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.syes.mgalery.core.trash.AutoEmptyCoordinator
import com.syes.mgalery.domain.model.AppSettings
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.usecase.settings.ObserveAppSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/**
 * App-wide state for an activity shell: settings (`null` until loaded, keeps the splash up) and
 * the on-open auto-empty request.
 */
@HiltViewModel
class AppShellViewModel @Inject constructor(
    observeAppSettings: ObserveAppSettings,
    private val autoEmptyCoordinator: AutoEmptyCoordinator,
) : ViewModel() {
    val settings: StateFlow<AppSettings?> = observeAppSettings()
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /**
     * Set when Veil came back after the grace period and something Veil trashed is still in the bin.
     */
    val autoEmptyRequest: StateFlow<ConsentRequest?> = autoEmptyCoordinator.pending

    fun takeAutoEmptyRequest(): ConsentRequest? = autoEmptyCoordinator.take()

    fun onAutoEmptyResult(granted: Boolean) = autoEmptyCoordinator.onResult(granted)
}
