package com.syes.mgalery.domain.usecase.settings

import com.syes.mgalery.domain.model.ThemeMode
import com.syes.mgalery.domain.policy.GridColumns
import com.syes.mgalery.domain.repository.SettingsRepository
import javax.inject.Inject

class SetThemeMode @Inject constructor(private val repository: SettingsRepository) {
    suspend operator fun invoke(mode: ThemeMode) = repository.setThemeMode(mode)
}

class SetDynamicColor @Inject constructor(private val repository: SettingsRepository) {
    suspend operator fun invoke(enabled: Boolean) = repository.setDynamicColor(enabled)
}

class SetGridColumns @Inject constructor(private val repository: SettingsRepository) {
    suspend operator fun invoke(columns: Int) =
        repository.setGridColumns(GridColumns.clamp(columns))
}

class CompleteOnboarding @Inject constructor(private val repository: SettingsRepository) {
    suspend operator fun invoke() = repository.setOnboardingDone()
}
