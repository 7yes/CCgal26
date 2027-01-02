package com.syes.mgalery.domain.repository

import com.syes.mgalery.domain.model.AppSettings
import com.syes.mgalery.domain.model.ThemeMode
import kotlinx.coroutines.flow.Flow

interface SettingsRepository {
    val settings: Flow<AppSettings>
    suspend fun setThemeMode(mode: ThemeMode)
    suspend fun setDynamicColor(enabled: Boolean)
    suspend fun setGridColumns(columns: Int)
    suspend fun setOnboardingDone()
}
