package com.syes.mgalery

import com.syes.mgalery.core.trash.AutoEmptyCoordinator
import com.syes.mgalery.core.ui.AppMessage
import com.syes.mgalery.core.ui.AppMessages
import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.domain.testing.FakeAutoEmptyRepository
import com.syes.mgalery.domain.testing.FakeAutoEmptyScheduler
import com.syes.mgalery.domain.testing.FakeLockRepository
import com.syes.mgalery.domain.testing.FakeSettingsRepository
import com.syes.mgalery.domain.testing.FakeTrashRepository
import com.syes.mgalery.domain.testing.TestClock
import com.syes.mgalery.domain.usecase.privacy.LockVeil
import com.syes.mgalery.domain.usecase.privacy.ObserveLockState
import com.syes.mgalery.domain.usecase.settings.ObserveAppSettings
import com.syes.mgalery.domain.usecase.trash.CompleteConsent
import com.syes.mgalery.domain.usecase.trash.OnAppBackgrounded
import com.syes.mgalery.domain.usecase.trash.OnAppForegrounded
import com.syes.mgalery.domain.usecase.trash.RequestAutoEmpty
import com.syes.mgalery.testing.MainDispatcherRule
import java.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class AppShellViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val lock = FakeLockRepository()
    private val appMessages = AppMessages()

    private fun TestScope.viewModel(): AppShellViewModel {
        val store = FakeAutoEmptyRepository()
        val scheduler = FakeAutoEmptyScheduler()
        val clock = TestClock(Instant.parse("2026-12-10T10:00:00Z"))
        val trash = FakeTrashRepository()
        return AppShellViewModel(
            ObserveAppSettings(FakeSettingsRepository()),
            AutoEmptyCoordinator(
                OnAppBackgrounded(store, scheduler, clock),
                OnAppForegrounded(store, scheduler, clock),
                RequestAutoEmpty(trash),
                CompleteConsent(trash),
                backgroundScope,
            ),
            ObserveLockState(lock),
            LockVeil(lock),
            appMessages,
        )
    }

    @Test
    fun `a private tag's name is dropped when it is delivered while Veil is locked`() = runTest {
        val viewModel = viewModel()
        lock.set(LockState.UNLOCKED)
        appMessages.post(AppMessage.HiddenByPrivateTag("Ana"))
        assertEquals(AppMessage.HiddenByPrivateTag("Ana"), viewModel.messages.first())

        // Posted while unlocked, delivered after the lock.
        appMessages.post(AppMessage.HiddenByPrivateTag("Ana"))
        lock.set(LockState.LOCKED)
        appMessages.post(AppMessage.NoScreenLock)
        assertEquals(AppMessage.NoScreenLock, viewModel.messages.first())
    }
}
