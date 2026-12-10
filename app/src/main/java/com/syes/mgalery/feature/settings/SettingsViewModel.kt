package com.syes.mgalery.feature.settings

import androidx.lifecycle.viewModelScope
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.domain.usecase.access.CanManageMedia
import com.syes.mgalery.domain.usecase.settings.ObserveAppSettings
import com.syes.mgalery.domain.usecase.settings.SetDynamicColor
import com.syes.mgalery.domain.usecase.settings.SetThemeMode
import com.syes.mgalery.feature.settings.SettingsContract.Effect
import com.syes.mgalery.feature.settings.SettingsContract.Intent
import com.syes.mgalery.feature.settings.SettingsContract.State
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

@HiltViewModel
class SettingsViewModel @Inject constructor(
    observeAppSettings: ObserveAppSettings,
    private val setThemeMode: SetThemeMode,
    private val setDynamicColor: SetDynamicColor,
    private val canManageMedia: CanManageMedia,
) : MviViewModel<State, Intent, Effect>(State()) {

    init {
        observeAppSettings()
            .onEach { settings ->
                reduce {
                    copy(themeMode = settings.themeMode, dynamicColor = settings.dynamicColor)
                }
            }
            .launchIn(viewModelScope)
        refreshMediaManagement()
    }

    override fun handleIntent(intent: Intent) {
        when (intent) {
            is Intent.ThemeSelected -> viewModelScope.launch { setThemeMode(intent.mode) }

            is Intent.DynamicColorToggled ->
                viewModelScope.launch { setDynamicColor(intent.enabled) }

            Intent.AllowMediaManagementClicked -> emit(Effect.OpenMediaManagementSettings)

            Intent.Resumed -> refreshMediaManagement()
        }
    }

    private fun refreshMediaManagement() {
        val allowed = canManageMedia()
        reduce { copy(mediaManagementAllowed = allowed) }
    }
}
