package com.syes.mgalery.domain.usecase.settings

import app.cash.turbine.test
import com.syes.mgalery.domain.model.AppSettings
import com.syes.mgalery.domain.model.ThemeMode
import com.syes.mgalery.domain.testing.FakeSettingsRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class ObserveAppSettingsTest {

    @Test
    fun `emits defaults then every change`() = runTest {
        val repository = FakeSettingsRepository()
        val observe = ObserveAppSettings(repository)

        observe().test {
            assertEquals(AppSettings(ThemeMode.SYSTEM, dynamicColor = false), awaitItem())
            repository.setThemeMode(ThemeMode.DARK)
            assertEquals(AppSettings(ThemeMode.DARK, dynamicColor = false), awaitItem())
            repository.setDynamicColor(true)
            assertEquals(AppSettings(ThemeMode.DARK, dynamicColor = true), awaitItem())
        }
    }
}
