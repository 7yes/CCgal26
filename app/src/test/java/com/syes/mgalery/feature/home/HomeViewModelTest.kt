package com.syes.mgalery.feature.home

import app.cash.turbine.test
import com.syes.mgalery.core.privacy.DeviceSecurity
import com.syes.mgalery.core.privacy.UnlockResult
import com.syes.mgalery.core.ui.AppMessage
import com.syes.mgalery.core.ui.AppMessages
import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.domain.model.MediaAccess
import com.syes.mgalery.domain.testing.FakeLockRepository
import com.syes.mgalery.domain.testing.FakeMediaAccessRepository
import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.testing.FakeRevealSelectionRepository
import com.syes.mgalery.domain.testing.FakeTagRepository
import com.syes.mgalery.domain.testing.revealedTags
import com.syes.mgalery.domain.usecase.access.GetMediaAccess
import com.syes.mgalery.domain.usecase.media.SyncMedia
import com.syes.mgalery.domain.usecase.privacy.GetLockCount
import com.syes.mgalery.domain.usecase.privacy.LockVeil
import com.syes.mgalery.domain.usecase.privacy.ObserveLockState
import com.syes.mgalery.domain.usecase.privacy.UnlockVeil
import com.syes.mgalery.feature.home.HomeContract.Effect
import com.syes.mgalery.feature.home.HomeContract.Intent
import com.syes.mgalery.testing.MainDispatcherRule
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class HomeViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val access = FakeMediaAccessRepository()
    private val media = FakeMediaRepository()

    private val lock = FakeLockRepository()
    private val selection = FakeRevealSelectionRepository()
    private val tags = FakeTagRepository()
    private val appMessages = AppMessages()
    private var secure = true

    private fun viewModel() = HomeViewModel(
        GetMediaAccess(access),
        SyncMedia(media),
        ObserveLockState(lock),
        revealedTags(lock, selection, tags),
        UnlockVeil(lock),
        LockVeil(lock),
        DeviceSecurity { secure },
        appMessages,
        GetLockCount(lock),
    )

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
    fun `partial access blocked by a permanent denial opens settings from the banner`() = runTest {
        access.current = MediaAccess.PARTIAL
        val viewModel = viewModel()
        viewModel.onIntent(Intent.Resumed)
        viewModel.effects.test {
            viewModel.onIntent(Intent.PermissionResult(permanentlyDenied = true))
            assertTrue(viewModel.state.value.permanentlyDenied)
            viewModel.onIntent(Intent.GrantAccessClicked)
            assertEquals(Effect.OpenAppSettings, awaitItem())
        }
    }

    @Test
    fun `partial access not blocked launches the request from the banner`() = runTest {
        access.current = MediaAccess.PARTIAL
        val viewModel = viewModel()
        viewModel.onIntent(Intent.Resumed)
        viewModel.effects.test {
            viewModel.onIntent(Intent.PermissionResult(permanentlyDenied = false))
            assertFalse(viewModel.state.value.permanentlyDenied)
            viewModel.onIntent(Intent.GrantAccessClicked)
            assertEquals(Effect.RequestPhotosPermission, awaitItem())
        }
    }

    @Test
    fun `full access clears a blocked flag`() = runTest {
        access.current = MediaAccess.PARTIAL
        val viewModel = viewModel()
        viewModel.onIntent(Intent.Resumed)
        viewModel.onIntent(Intent.PermissionResult(permanentlyDenied = true))
        access.current = MediaAccess.FULL
        viewModel.onIntent(Intent.PermissionResult(permanentlyDenied = true))
        assertFalse(viewModel.state.value.permanentlyDenied)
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

    @Test
    fun `the lock asks for biometrics on a secure device`() = runTest {
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.LockClicked)
            assertEquals(Effect.RequestUnlock, awaitItem())
        }
    }

    @Test
    fun `without a screen lock the lock explains and stays locked`() = runTest {
        secure = false
        viewModel().onIntent(Intent.LockClicked)

        assertEquals(AppMessage.NoScreenLock, appMessages.messages.first())
        assertEquals(LockState.LOCKED, lock.state.value)
    }

    @Test
    fun `a successful unlock reveals the selection and counts it`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        selection.state.value = setOf(ana.id)
        val viewModel = viewModel()

        viewModel.onIntent(Intent.LockClicked)
        viewModel.onIntent(Intent.UnlockFinished(UnlockResult.Success))

        assertEquals(LockState.UNLOCKED, lock.state.value)
        assertTrue(viewModel.state.value.unlocked)
        assertEquals(1, viewModel.state.value.revealedCount)
    }

    @Test
    fun `unlocking with nothing selected says where to choose`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.LockClicked)
        viewModel.onIntent(Intent.UnlockFinished(UnlockResult.Success))

        assertEquals(AppMessage.NothingRevealed, appMessages.messages.first())
    }

    @Test
    fun `an unlock that finishes after a lock is ignored`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.LockClicked)
        lock.set(LockState.LOCKED) // the app left with the prompt up

        viewModel.onIntent(Intent.UnlockFinished(UnlockResult.Success))

        assertEquals(LockState.LOCKED, lock.state.value)
        assertFalse(viewModel.state.value.unlocked)
    }

    @Test
    fun `an unlock nobody asked for is ignored`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.LockClicked)
        viewModel.onIntent(Intent.UnlockFinished(UnlockResult.Cancelled))

        viewModel.onIntent(Intent.UnlockFinished(UnlockResult.Success))

        assertEquals(LockState.LOCKED, lock.state.value)
    }

    @Test
    fun `a prompt result lost to a rotation doesn't leave the lock dead`() = runTest {
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.LockClicked)
            assertEquals(Effect.RequestUnlock, awaitItem())
            viewModel.onIntent(Intent.Resumed)
            viewModel.onIntent(Intent.LockClicked)
            assertEquals(Effect.RequestUnlock, awaitItem())
        }
    }

    @Test
    fun `a success that arrives after resuming still unlocks`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.LockClicked)
        viewModel.onIntent(Intent.Resumed)

        viewModel.onIntent(Intent.UnlockFinished(UnlockResult.Success))

        assertEquals(LockState.UNLOCKED, lock.state.value)
    }

    @Test
    fun `a second tap while the prompt is up asks once`() = runTest {
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.LockClicked)
            assertEquals(Effect.RequestUnlock, awaitItem())
            viewModel.onIntent(Intent.LockClicked)
            expectNoEvents()

            // Finished (or stale after a lock): the next tap asks again.
            viewModel.onIntent(Intent.UnlockFinished(UnlockResult.Cancelled))
            viewModel.onIntent(Intent.LockClicked)
            assertEquals(Effect.RequestUnlock, awaitItem())
            lock.set(LockState.LOCKED)
            viewModel.onIntent(Intent.LockClicked)
            assertEquals(Effect.RequestUnlock, awaitItem())
        }
    }

    @Test
    fun `a failed unlock shows the system message and stays locked`() = runTest {
        viewModel().onIntent(Intent.UnlockFinished(UnlockResult.Failed("Too many attempts")))

        assertEquals(AppMessage.UnlockFailed("Too many attempts"), appMessages.messages.first())
        assertEquals(LockState.LOCKED, lock.state.value)
    }

    @Test
    fun `a cancelled unlock stays locked`() = runTest {
        viewModel().onIntent(Intent.UnlockFinished(UnlockResult.Cancelled))

        assertEquals(LockState.LOCKED, lock.state.value)
    }

    @Test
    fun `the button locks an unlocked Veil at once`() = runTest {
        lock.set(LockState.UNLOCKED)
        val viewModel = viewModel()

        viewModel.onIntent(Intent.LockClicked)

        assertEquals(LockState.LOCKED, lock.state.value)
        assertFalse(viewModel.state.value.unlocked)
    }
}
