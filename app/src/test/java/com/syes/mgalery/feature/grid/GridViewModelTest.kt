package com.syes.mgalery.feature.grid

import app.cash.turbine.test
import com.syes.mgalery.domain.model.AppSettings
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.testing.FakeSettingsRepository
import com.syes.mgalery.domain.usecase.media.ObservePagedMedia
import com.syes.mgalery.domain.usecase.settings.ObserveAppSettings
import com.syes.mgalery.domain.usecase.settings.SetGridColumns
import com.syes.mgalery.feature.grid.GridContract.Effect
import com.syes.mgalery.feature.grid.GridContract.Intent
import com.syes.mgalery.testing.MainDispatcherRule
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class GridViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val settings = FakeSettingsRepository(AppSettings(gridColumns = 3))
    private val media = FakeMediaRepository()
    private val clock = MutableClock(Instant.parse("2026-12-09T12:00:00Z"))

    private fun viewModel() = GridViewModel(
        MediaFilter.All,
        ObservePagedMedia(media),
        ObserveAppSettings(settings),
        SetGridColumns(settings),
        clock,
    )

    @Test
    fun `columns follow the saved setting`() = runTest {
        assertEquals(3, viewModel().state.value.columns)
    }

    @Test
    fun `pinch saves the clamped column count`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.ColumnsChanged(9))
        assertEquals(6, settings.state.value.gridColumns)
        assertEquals(6, viewModel.state.value.columns)
    }

    @Test
    fun `photo click opens the viewer`() = runTest {
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.PhotoClicked(42))
            assertEquals(Effect.OpenViewer(42), awaitItem())
        }
    }

    @Test
    fun `resuming on a new day refreshes the date headers`() = runTest {
        val viewModel = viewModel()
        clock.now = Instant.parse("2026-12-10T08:00:00Z")
        viewModel.effects.test {
            viewModel.onIntent(Intent.Resumed)
            assertEquals(Effect.RefreshPhotos, awaitItem())
        }
    }

    @Test
    fun `resuming on the same day keeps the headers`() = runTest {
        val viewModel = viewModel()
        clock.now = Instant.parse("2026-12-09T23:00:00Z")
        viewModel.effects.test {
            viewModel.onIntent(Intent.Resumed)
            expectNoEvents()
        }
    }

    private class MutableClock(var now: Instant) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this

        override fun instant(): Instant = now
    }
}
