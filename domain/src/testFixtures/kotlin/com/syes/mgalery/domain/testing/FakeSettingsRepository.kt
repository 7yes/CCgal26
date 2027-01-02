package com.syes.mgalery.domain.testing

import com.syes.mgalery.domain.model.AppSettings
import com.syes.mgalery.domain.model.ThemeMode
import com.syes.mgalery.domain.policy.GridColumns
import com.syes.mgalery.domain.repository.SettingsRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

class FakeSettingsRepository(initial: AppSettings = AppSettings()) : SettingsRepository {
    val state = MutableStateFlow(initial)
    override val settings: Flow<AppSettings> = state

    override suspend fun setThemeMode(mode: ThemeMode) = state.update { it.copy(themeMode = mode) }
    override suspend fun setDynamicColor(enabled: Boolean) =
        state.update { it.copy(dynamicColor = enabled) }
    override suspend fun setGridColumns(columns: Int) =
        state.update { it.copy(gridColumns = GridColumns.clamp(columns)) }
    override suspend fun setOnboardingDone() = state.update { it.copy(onboardingDone = true) }
}
