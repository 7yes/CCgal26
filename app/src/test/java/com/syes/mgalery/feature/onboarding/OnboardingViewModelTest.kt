package com.syes.mgalery.feature.onboarding

import app.cash.turbine.test
import com.syes.mgalery.domain.model.MediaAccess
import com.syes.mgalery.domain.testing.FakeMediaAccessRepository
import com.syes.mgalery.domain.testing.FakeSettingsRepository
import com.syes.mgalery.domain.usecase.access.CanManageMedia
import com.syes.mgalery.domain.usecase.access.GetMediaAccess
import com.syes.mgalery.domain.usecase.settings.CompleteOnboarding
import com.syes.mgalery.feature.onboarding.OnboardingContract.Effect
import com.syes.mgalery.feature.onboarding.OnboardingContract.Intent
import com.syes.mgalery.feature.onboarding.OnboardingContract.State
import com.syes.mgalery.feature.onboarding.OnboardingContract.Step
import com.syes.mgalery.testing.MainDispatcherRule
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class OnboardingViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val access = FakeMediaAccessRepository(current = MediaAccess.NONE)
    private val settings = FakeSettingsRepository()

    private fun viewModel() = OnboardingViewModel(
        GetMediaAccess(access),
        CanManageMedia(access),
        CompleteOnboarding(settings),
    )

    @Test
    fun `allow asks for the photo permission`() = runTest {
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.AllowPhotosClicked)
            assertEquals(Effect.RequestPhotosPermission, awaitItem())
        }
    }

    @Test
    fun `a denial explains, a permanent denial sends to settings`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.PhotosPermissionResult(permanentlyDenied = true))
        assertEquals(State(photosDenied = true, permanentlyDenied = true), viewModel.state.value)
        viewModel.effects.test {
            viewModel.onIntent(Intent.AllowPhotosClicked)
            assertEquals(Effect.OpenAppSettings, awaitItem())
        }
    }

    @Test
    fun `granted photos moves to media management`() = runTest {
        access.current = MediaAccess.PARTIAL
        val viewModel = viewModel()
        viewModel.onIntent(Intent.PhotosPermissionResult(permanentlyDenied = false))
        assertEquals(Step.MEDIA_MANAGEMENT, viewModel.state.value.step)
    }

    @Test
    fun `returning from settings with access advances`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.PhotosPermissionResult(permanentlyDenied = true))
        access.current = MediaAccess.FULL
        viewModel.onIntent(Intent.Resumed)
        assertEquals(Step.MEDIA_MANAGEMENT, viewModel.state.value.step)
    }

    @Test
    fun `resuming with access already granted advances`() = runTest {
        access.current = MediaAccess.FULL
        val viewModel = viewModel()
        viewModel.onIntent(Intent.Resumed)
        assertEquals(Step.MEDIA_MANAGEMENT, viewModel.state.value.step)
    }

    @Test
    fun `media management already allowed finishes once`() = runTest {
        access.current = MediaAccess.FULL
        access.canManage = true
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.PhotosPermissionResult(permanentlyDenied = false))
            viewModel.onIntent(Intent.SkipMediaManagementClicked)
            assertEquals(Effect.Finished, awaitItem())
            expectNoEvents()
        }
        assertTrue(settings.state.value.onboardingDone)
    }

    @Test
    fun `skipping media management finishes`() = runTest {
        access.current = MediaAccess.FULL
        val viewModel = viewModel()
        viewModel.onIntent(Intent.PhotosPermissionResult(permanentlyDenied = false))
        viewModel.effects.test {
            viewModel.onIntent(Intent.SkipMediaManagementClicked)
            assertEquals(Effect.Finished, awaitItem())
        }
        assertTrue(settings.state.value.onboardingDone)
    }
}
