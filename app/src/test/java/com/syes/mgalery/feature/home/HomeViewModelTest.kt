package com.syes.mgalery.feature.home

import app.cash.turbine.test
import com.syes.mgalery.core.privacy.DeviceSecurity
import com.syes.mgalery.core.privacy.UnlockResult
import com.syes.mgalery.core.ui.AppMessage
import com.syes.mgalery.core.ui.AppMessages
import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.domain.model.MediaAccess
import com.syes.mgalery.domain.model.VaultOverview
import com.syes.mgalery.domain.testing.FakeLockRepository
import com.syes.mgalery.domain.testing.FakeMediaAccessRepository
import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.testing.FakeRevealSelectionRepository
import com.syes.mgalery.domain.testing.FakeTagRepository
import com.syes.mgalery.domain.testing.FakeVaultRepository
import com.syes.mgalery.domain.testing.fakeVaultOriginalsRequest
import com.syes.mgalery.domain.testing.revealedTags
import com.syes.mgalery.domain.usecase.access.GetMediaAccess
import com.syes.mgalery.domain.usecase.media.SyncMedia
import com.syes.mgalery.domain.usecase.privacy.GetLockCount
import com.syes.mgalery.domain.usecase.privacy.LockVeil
import com.syes.mgalery.domain.usecase.privacy.ObserveLockState
import com.syes.mgalery.domain.usecase.privacy.UnlockVeil
import com.syes.mgalery.domain.usecase.vault.CompleteVaultOriginalsDelete
import com.syes.mgalery.domain.usecase.vault.RequestVaultOriginalsDelete
import com.syes.mgalery.domain.usecase.vault.SecureVanishedVaultOriginals
import com.syes.mgalery.domain.usecase.vault.VaultCoordinator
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
    private val vault = FakeVaultRepository()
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
        VaultCoordinator(vault, tags),
        RequestVaultOriginalsDelete(vault),
        CompleteVaultOriginalsDelete(vault),
        SecureVanishedVaultOriginals(vault),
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

    // --- Finish securing

    private fun pending(count: Int) {
        vault.overview.value = VaultOverview.EMPTY.copy(awaitingOriginalDelete = count)
    }

    @Test
    fun `the pending count follows the vault overview`() = runTest {
        val viewModel = viewModel()
        assertEquals(0, viewModel.state.value.pendingOriginals)

        pending(3)
        assertEquals(3, viewModel.state.value.pendingOriginals)

        pending(0)
        assertEquals(0, viewModel.state.value.pendingOriginals)
    }

    @Test
    fun `finish securing launches the originals request`() = runTest {
        pending(2)
        val request = fakeVaultOriginalsRequest(4, 5)
        vault.originalsRequest = request
        val viewModel = viewModel()

        viewModel.effects.test {
            viewModel.onIntent(Intent.FinishSecuringClicked)
            assertEquals(Effect.LaunchConsent(request), awaitItem())
        }
        // Nothing is completed or launched on its own.
        assertTrue(vault.originalsCompleted.isEmpty())
    }

    @Test
    fun `finish securing with nothing to delete launches nothing`() = runTest {
        pending(1)
        vault.originalsRequest = null
        val viewModel = viewModel()

        viewModel.effects.test {
            viewModel.onIntent(Intent.FinishSecuringClicked)
            expectNoEvents()
        }
        assertEquals(1, vault.originalsRequestCalls)
        // Not a silent no-op: the user is told.
        assertEquals(AppMessage.NothingToFinish, appMessages.messages.first())
    }

    @Test
    fun `originals that vanished are secured at start without a tap`() = runTest {
        pending(3)
        vault.vanishedToSecure = 2

        val viewModel = viewModel()

        assertEquals(1, viewModel.state.value.pendingOriginals)
        assertEquals(1, vault.secureVanishedCalls)
        assertEquals(0, vault.originalsRequestCalls)
    }

    @Test
    fun `a granted answer completes the request and the banner goes away`() = runTest {
        pending(2)
        val request = fakeVaultOriginalsRequest(4, 5)
        vault.originalsRequest = request
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.FinishSecuringClicked)
            awaitItem()
        }

        viewModel.onIntent(Intent.OriginalsConsentResult(granted = true))

        assertEquals(listOf(request to true), vault.originalsCompleted)
        assertEquals(0, viewModel.state.value.pendingOriginals)
    }

    @Test
    fun `a denied answer keeps the banner and says Cancelled`() = runTest {
        pending(2)
        vault.originalsRequest = fakeVaultOriginalsRequest(4, 5)
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.FinishSecuringClicked)
            awaitItem()
        }

        viewModel.onIntent(Intent.OriginalsConsentResult(granted = false))

        assertEquals(2, viewModel.state.value.pendingOriginals)
        assertEquals(AppMessage.Cancelled, appMessages.messages.first())
    }

    @Test
    fun `more than one batch leaves the banner for the next tap`() = runTest {
        pending(600)
        vault.originalsRequest = fakeVaultOriginalsRequest(*LongArray(500) { it + 1L })
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.FinishSecuringClicked)
            awaitItem()
            viewModel.onIntent(Intent.OriginalsConsentResult(granted = true))
            assertEquals(100, viewModel.state.value.pendingOriginals)
            viewModel.onIntent(Intent.FinishSecuringClicked)
            awaitItem()
        }
    }

    @Test
    fun `a result nobody asked for is ignored`() = runTest {
        pending(2)
        val viewModel = viewModel()

        viewModel.onIntent(Intent.OriginalsConsentResult(granted = true))

        assertTrue(vault.originalsCompleted.isEmpty())
    }

    @Test
    fun `the answer to the originals dialog reconciles what waited behind it`() = runTest {
        pending(1)
        vault.originalsRequest = fakeVaultOriginalsRequest(4)
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.FinishSecuringClicked)
            awaitItem()
        }
        assertEquals(0, vault.reconcileCalls)

        viewModel.onIntent(Intent.OriginalsConsentResult(granted = false))

        assertEquals(1, vault.reconcileCalls)
    }

    // --- Vault progress and the location prompt

    @Test
    fun `progress follows the vault`() = runTest {
        val viewModel = viewModel()

        vault.overview.value = VaultOverview.EMPTY.copy(
            queued = 3,
            running = 1,
            restoring = 2,
            needsLocationAccess = 1,
            stalledRestores = 1,
        )

        val state = viewModel.state.value
        assertEquals(3, state.securing)
        assertEquals(1, state.restoring)
        assertEquals(1, state.locationWaiting)
        assertEquals(1, state.stalledRestores)
    }

    @Test
    fun `allow asks for the location permission`() = runTest {
        val viewModel = viewModel()

        viewModel.effects.test {
            viewModel.onIntent(Intent.AllowLocationClicked)
            assertEquals(Effect.RequestLocationPermission, awaitItem())
        }
    }

    @Test
    fun `a grant runs the waiting moves`() = runTest {
        val viewModel = viewModel()

        viewModel.onIntent(Intent.LocationPermissionResult(granted = true, blocked = false))

        assertEquals(1, vault.resumeCalls)
        assertFalse(viewModel.state.value.locationBlocked)
    }

    @Test
    fun `a refusal runs nothing, and once blocked allow opens settings`() = runTest {
        val viewModel = viewModel()

        viewModel.onIntent(Intent.LocationPermissionResult(granted = false, blocked = false))
        assertFalse(viewModel.state.value.locationBlocked)
        viewModel.onIntent(Intent.LocationPermissionResult(granted = false, blocked = true))

        assertEquals(0, vault.resumeCalls)
        assertTrue(viewModel.state.value.locationBlocked)
        viewModel.effects.test {
            viewModel.onIntent(Intent.AllowLocationClicked)
            assertEquals(Effect.OpenAppSettings, awaitItem())
        }
    }

    @Test
    fun `the permission state read on resume sets and clears blocked`() = runTest {
        val viewModel = viewModel()

        viewModel.onIntent(Intent.LocationPermissionChecked(granted = false, blocked = true))
        assertTrue(viewModel.state.value.locationBlocked)

        // Granted in Settings meanwhile.
        viewModel.onIntent(Intent.LocationPermissionChecked(granted = true, blocked = false))
        assertFalse(viewModel.state.value.locationBlocked)
    }

    @Test
    fun `resuming with moves waiting for the permission retries them`() = runTest {
        vault.overview.value = VaultOverview.EMPTY.copy(queued = 2, needsLocationAccess = 2)
        val viewModel = viewModel()

        viewModel.onIntent(Intent.Resumed)

        assertEquals(1, vault.resumeCalls)
    }

    @Test
    fun `resuming with nothing waiting does not touch the vault`() = runTest {
        val viewModel = viewModel()

        viewModel.onIntent(Intent.Resumed)

        assertEquals(0, vault.resumeCalls)
    }

    @Test
    fun `retry restores is the user's explicit request`() = runTest {
        val viewModel = viewModel()

        viewModel.onIntent(Intent.RetryRestoresClicked)

        assertEquals(1, vault.retryCalls)
    }

    @Test
    fun `a second tap while the dialog is up launches nothing`() = runTest {
        pending(2)
        vault.originalsRequest = fakeVaultOriginalsRequest(4, 5)
        val viewModel = viewModel()

        viewModel.effects.test {
            viewModel.onIntent(Intent.FinishSecuringClicked)
            awaitItem()
            viewModel.onIntent(Intent.FinishSecuringClicked)
            expectNoEvents()
        }
        assertEquals(1, vault.originalsRequestCalls)
    }
}
