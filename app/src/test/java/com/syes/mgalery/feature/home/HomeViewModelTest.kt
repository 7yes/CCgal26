package com.syes.mgalery.feature.home

import app.cash.turbine.test
import com.syes.mgalery.domain.model.MediaAccess
import com.syes.mgalery.domain.testing.FakeMediaAccessRepository
import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.usecase.access.GetMediaAccess
import com.syes.mgalery.domain.usecase.media.SyncMedia
import com.syes.mgalery.feature.home.HomeContract.Effect
import com.syes.mgalery.feature.home.HomeContract.Intent
import com.syes.mgalery.testing.MainDispatcherRule
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class HomeViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val access = FakeMediaAccessRepository()
    private val media = FakeMediaRepository()

    private fun viewModel() = HomeViewModel(GetMediaAccess(access), SyncMedia(media))

    @Test
    fun `access is known before the first resume`() = runTest {
        // Home fades in (STARTED, not yet RESUMED) right after onboarding: it must not render blank.
        assertEquals(MediaAccess.FULL, viewModel().state.value.access)
        assertEquals(1, media.syncCount)
    }

    @Test
    fun `first resume records access and syncs`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.Resumed)
        assertEquals(MediaAccess.FULL, viewModel.state.value.access)
        assertEquals(1, media.syncCount)
    }

    @Test
    fun `resume with unchanged access does not sync again`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.Resumed)
        viewModel.onIntent(Intent.Resumed)
        assertEquals(1, media.syncCount)
    }

    @Test
    fun `no access shows the grant state without syncing`() = runTest {
        access.current = MediaAccess.NONE
        val viewModel = viewModel()
        viewModel.onIntent(Intent.Resumed)
        assertEquals(MediaAccess.NONE, viewModel.state.value.access)
        assertEquals(0, media.syncCount)
    }

    @Test
    fun `grant asks for the permission, then for settings once permanently denied`() = runTest {
        access.current = MediaAccess.NONE
        val viewModel = viewModel()
        viewModel.onIntent(Intent.Resumed)
        viewModel.effects.test {
            viewModel.onIntent(Intent.GrantAccessClicked)
            assertEquals(Effect.RequestPhotosPermission, awaitItem())
            viewModel.onIntent(Intent.PermissionResult(permanentlyDenied = true))
            viewModel.onIntent(Intent.GrantAccessClicked)
            assertEquals(Effect.OpenAppSettings, awaitItem())
        }
    }

    @Test
    fun `allowing all from the banner syncs with the new access`() = runTest {
        access.current = MediaAccess.PARTIAL
        val viewModel = viewModel()
        viewModel.onIntent(Intent.Resumed)
        access.current = MediaAccess.FULL
        viewModel.onIntent(Intent.PermissionResult(permanentlyDenied = false))
        assertEquals(MediaAccess.FULL, viewModel.state.value.access)
        assertEquals(2, media.syncCount)
    }

    @Test
    fun `a new partial selection syncs again`() = runTest {
        access.current = MediaAccess.PARTIAL
        val viewModel = viewModel()
        viewModel.onIntent(Intent.Resumed)
        viewModel.onIntent(Intent.PermissionResult(permanentlyDenied = false))
        assertEquals(2, media.syncCount)
    }
}
