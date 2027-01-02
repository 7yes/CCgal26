package com.syes.mgalery.feature.bin

import app.cash.turbine.test
import com.syes.mgalery.core.trash.TrashMessage
import com.syes.mgalery.domain.model.AppSettings
import com.syes.mgalery.domain.model.ConsentKind
import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.domain.testing.FakeConsentRequest
import com.syes.mgalery.domain.testing.FakeLockRepository
import com.syes.mgalery.domain.testing.FakeSettingsRepository
import com.syes.mgalery.domain.testing.FakeTrashRepository
import com.syes.mgalery.domain.testing.mediaItem
import com.syes.mgalery.domain.testing.revealedTags
import com.syes.mgalery.domain.usecase.privacy.ObserveLockState
import com.syes.mgalery.domain.usecase.settings.ObserveAppSettings
import com.syes.mgalery.domain.usecase.settings.SetGridColumns
import com.syes.mgalery.domain.usecase.trash.ObservePagedTrash
import com.syes.mgalery.feature.bin.BinContract.Confirm
import com.syes.mgalery.feature.bin.BinContract.Effect
import com.syes.mgalery.feature.bin.BinContract.Intent
import com.syes.mgalery.testing.MainDispatcherRule
import com.syes.mgalery.testing.trashActions
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class BinViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val settings = FakeSettingsRepository(AppSettings(gridColumns = 4))
    private val trash = FakeTrashRepository().apply {
        trashed.value = listOf(mediaItem(1), mediaItem(2))
    }

    private val lock = FakeLockRepository()

    private fun viewModel() = BinViewModel(
        ObservePagedTrash(trash, revealedTags(lock)),
        ObserveAppSettings(settings),
        SetGridColumns(settings),
        trashActions(trash),
        ObserveLockState(lock),
    )

    @Test
    fun `locking clears the selection and its pending delete`() = runTest {
        // Per-item bin lookups aren't filtered: a selection must not outlive the reveal.
        lock.set(LockState.UNLOCKED)
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(1L, 2L)))
        viewModel.onIntent(Intent.DeleteSelected)

        lock.set(LockState.LOCKED)

        assertTrue(viewModel.state.value.selection.isEmpty())
        assertNull(viewModel.state.value.confirm)
    }

    @Test
    fun `columns follow the saved setting`() = runTest {
        assertEquals(4, viewModel().state.value.columns)
    }

    @Test
    fun `a tap selects and deselects (the bin has no viewer)`() = runTest {
        val viewModel = viewModel()

        viewModel.onIntent(Intent.PhotoClicked(1))
        assertEquals(setOf(1L), viewModel.state.value.selection)

        viewModel.onIntent(Intent.PhotoClicked(1))
        assertTrue(viewModel.state.value.selection.isEmpty())
    }

    @Test
    fun `restore asks for consent and reports the result`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(1L)))

        viewModel.effects.test {
            viewModel.onIntent(Intent.RestoreSelected)
            assertEquals(
                Effect.LaunchConsent(FakeConsentRequest(ConsentKind.RESTORE, listOf(1L))),
                awaitItem(),
            )
            viewModel.onIntent(Intent.ConsentResult(granted = true))
            assertEquals(Effect.ShowMessage(TrashMessage.Restored(1)), awaitItem())
        }
        assertTrue(viewModel.state.value.selection.isEmpty())
    }

    @Test
    fun `restore all brings everything back`() = runTest {
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.RestoreAll)
            assertEquals(
                Effect.LaunchConsent(FakeConsentRequest(ConsentKind.RESTORE, listOf(1L, 2L))),
                awaitItem(),
            )
        }
    }

    @Test
    fun `delete forever is confirmed first`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(2L)))

        viewModel.onIntent(Intent.DeleteSelected)
        assertEquals(Confirm.DeleteSelected(1), viewModel.state.value.confirm)

        viewModel.effects.test {
            viewModel.onIntent(Intent.Confirmed)
            assertEquals(
                Effect.LaunchConsent(FakeConsentRequest(ConsentKind.DELETE, listOf(2L))),
                awaitItem(),
            )
        }
        assertNull(viewModel.state.value.confirm)
    }

    @Test
    fun `an approved delete forever ends the selection and says so`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(2L)))
        viewModel.onIntent(Intent.DeleteSelected)

        viewModel.effects.test {
            viewModel.onIntent(Intent.Confirmed)
            awaitItem()
            viewModel.onIntent(Intent.ConsentResult(granted = true))
            assertEquals(Effect.ShowMessage(TrashMessage.Deleted(1)), awaitItem())
        }
        assertTrue(viewModel.state.value.selection.isEmpty())
    }

    @Test
    fun `empty bin deletes everything once confirmed`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.EmptyBin)
        assertEquals(Confirm.EmptyBin, viewModel.state.value.confirm)

        viewModel.effects.test {
            viewModel.onIntent(Intent.Confirmed)
            assertEquals(
                Effect.LaunchConsent(FakeConsentRequest(ConsentKind.DELETE, listOf(1L, 2L))),
                awaitItem(),
            )
        }
    }

    @Test
    fun `dismissing the confirmation deletes nothing`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.EmptyBin)

        viewModel.effects.test {
            viewModel.onIntent(Intent.ConfirmDismissed)
            expectNoEvents()
        }
        assertNull(viewModel.state.value.confirm)
    }

    @Test
    fun `a declined request keeps the selection`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(1L)))

        viewModel.effects.test {
            viewModel.onIntent(Intent.RestoreSelected)
            awaitItem()
            viewModel.onIntent(Intent.ConsentResult(granted = false))
            assertEquals(Effect.ShowMessage(TrashMessage.Cancelled), awaitItem())
        }
        assertEquals(setOf(1L), viewModel.state.value.selection)
    }
}
