package com.syes.mgalery.feature.settings

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.domain.model.ThemeMode

object SettingsContract {
    data class State(
        val themeMode: ThemeMode = ThemeMode.SYSTEM,
        val dynamicColor: Boolean = false,
        val mediaManagementAllowed: Boolean = false,
    ) : UiState

    sealed interface Intent : UiIntent {
        data class ThemeSelected(val mode: ThemeMode) : Intent
        data class DynamicColorToggled(val enabled: Boolean) : Intent
        data object AllowMediaManagementClicked : Intent
        data object Resumed : Intent
    }

    sealed interface Effect : UiEffect {
        data object OpenMediaManagementSettings : Effect
    }
}
