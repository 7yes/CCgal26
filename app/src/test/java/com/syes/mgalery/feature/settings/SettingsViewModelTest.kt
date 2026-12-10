package com.syes.mgalery.feature.settings

import app.cash.turbine.test
import com.syes.mgalery.domain.model.AppSettings
import com.syes.mgalery.domain.model.ThemeMode
import com.syes.mgalery.domain.testing.FakeMediaAccessRepository
import com.syes.mgalery.domain.testing.FakeSettingsRepository
import com.syes.mgalery.domain.usecase.access.CanManageMedia
import com.syes.mgalery.domain.usecase.settings.ObserveAppSettings
import com.syes.mgalery.domain.usecase.settings.SetDynamicColor
import com.syes.mgalery.domain.usecase.settings.SetThemeMode
import com.syes.mgalery.feature.settings.SettingsContract.Effect
import com.syes.mgalery.feature.settings.SettingsContract.Intent
import com.syes.mgalery.feature.settings.SettingsContract.State
import com.syes.mgalery.testing.MainDispatcherRule
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SettingsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val settings = FakeSettingsRepository(
        AppSettings(themeMode = ThemeMode.DARK, dynamicColor = true),
    )
    private val access = FakeMediaAccessRepository()

    private fun viewModel() = SettingsViewModel(
        ObserveAppSettings(settings),
        SetThemeMode(settings),
        SetDynamicColor(settings),
        CanManageMedia(access),
    )

    @Test
    fun `state mirrors the saved settings`() = runTest {
        assertEquals(
            State(ThemeMode.DARK, dynamicColor = true, mediaManagementAllowed = false),
            viewModel().state.value,
        )
    }

    @Test
    fun `choices are saved`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.ThemeSelected(ThemeMode.LIGHT))
        viewModel.onIntent(Intent.DynamicColorToggled(false))
        assertEquals(
            AppSettings(themeMode = ThemeMode.LIGHT, dynamicColor = false),
            settings.state.value,
        )
    }

    @Test
    fun `resume refreshes the media management status`() = runTest {
        val viewModel = viewModel()
        access.canManage = true
        viewModel.onIntent(Intent.Resumed)
        assertTrue(viewModel.state.value.mediaManagementAllowed)
    }

    @Test
    fun `allow opens the media management screen`() = runTest {
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.AllowMediaManagementClicked)
            assertEquals(Effect.OpenMediaManagementSettings, awaitItem())
        }
    }
}
