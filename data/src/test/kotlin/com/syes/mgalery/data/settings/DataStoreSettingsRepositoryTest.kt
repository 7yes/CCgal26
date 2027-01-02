package com.syes.mgalery.data.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.syes.mgalery.domain.model.AppSettings
import com.syes.mgalery.domain.model.ThemeMode
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DataStoreSettingsRepositoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `defaults when nothing stored`() = runTest {
        val repository = repository()
        assertEquals(AppSettings(), repository.settings.first())
    }

    @Test
    fun `persists theme mode and dynamic color`() = runTest {
        val repository = repository()
        repository.setThemeMode(ThemeMode.DARK)
        repository.setDynamicColor(true)
        assertEquals(AppSettings(ThemeMode.DARK, dynamicColor = true), repository.settings.first())
    }

    @Test
    fun `persists clamped grid columns and the onboarding flag`() = runTest {
        val repository = repository()
        repository.setGridColumns(9)
        repository.setOnboardingDone()
        val settings = repository.settings.first()
        assertEquals(6, settings.gridColumns)
        assertTrue(settings.onboardingDone)
    }

    private fun TestScope.repository() = DataStoreSettingsRepository(
        PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tmp.root, "settings.preferences_pb") },
        ),
    )
}
