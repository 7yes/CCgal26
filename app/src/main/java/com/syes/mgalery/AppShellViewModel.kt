package com.syes.mgalery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.syes.mgalery.domain.model.AppSettings
import com.syes.mgalery.domain.usecase.settings.ObserveAppSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/** App-wide settings for an activity shell; `null` until the first value is loaded (keeps the splash up). */
@HiltViewModel
class AppShellViewModel @Inject constructor(
    observeAppSettings: ObserveAppSettings,
) : ViewModel() {
    val settings: StateFlow<AppSettings?> = observeAppSettings()
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
}
