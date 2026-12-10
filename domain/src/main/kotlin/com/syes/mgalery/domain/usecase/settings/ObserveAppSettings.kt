package com.syes.mgalery.domain.usecase.settings

import com.syes.mgalery.domain.model.AppSettings
import com.syes.mgalery.domain.repository.SettingsRepository
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow

class ObserveAppSettings @Inject constructor(
    private val repository: SettingsRepository,
) {
    operator fun invoke(): Flow<AppSettings> = repository.settings
}
