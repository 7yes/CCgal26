package com.syes.mgalery.keys.gate

import app.cash.turbine.test
import com.syes.mgalery.core.privacy.DeviceSecurity
import com.syes.mgalery.core.privacy.UnlockResult
import com.syes.mgalery.core.vault.KeysSession
import com.syes.mgalery.keys.gate.KeysGateContract.Effect
import com.syes.mgalery.keys.gate.KeysGateContract.Gate
import com.syes.mgalery.keys.gate.KeysGateContract.Intent
import com.syes.mgalery.testing.MainDispatcherRule
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class KeysGateViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private var secure = true

    private val session = KeysSession()

    private fun viewModel() = KeysGateViewModel(DeviceSecurity { secure }, session)

    @Test
    fun `the keys session is open exactly while the gate is unlocked`() = runTest {
        val viewModel = viewModel()
        assertFalse(session.isOpen)
        viewModel.onIntent(Intent.Started)
        assertFalse(session.isOpen)
        viewModel.onIntent(Intent.UnlockFinished(UnlockResult.Success))
        assertTrue(session.isOpen)
        viewModel.onIntent(Intent.Stopped)
        assertFalse(session.isOpen)
    }

    @Test
    fun `a success after the stop does not open the session`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.Started)
        viewModel.onIntent(Intent.Stopped)
        viewModel.onIntent(Intent.UnlockFinished(UnlockResult.Success))
        assertFalse(session.isOpen)
    }

    @Test
    fun `a stop while the prompt is up still closes the session`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.Started)
        viewModel.onIntent(Intent.UnlockFinished(UnlockResult.Success))
        viewModel.onIntent(Intent.UnlockClicked)
        viewModel.onIntent(Intent.Stopped)
        assertFalse(session.isOpen)
    }

    @Test
    fun `no screen lock keeps the session closed`() = runTest {
        secure = false
        val viewModel = viewModel()
        viewModel.onIntent(Intent.Started)
        assertFalse(session.isOpen)
    }

    @Test
    fun `every start asks for the prompt, and a stop relocks`() = runTest {
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.Started)
            assertEquals(Effect.RequestUnlock, awaitItem())
            viewModel.onIntent(Intent.UnlockFinished(UnlockResult.Success))
            assertEquals(Gate.UNLOCKED, viewModel.state.value.gate)

            viewModel.onIntent(Intent.Stopped)
            assertEquals(Gate.LOCKED, viewModel.state.value.gate)
            viewModel.onIntent(Intent.Started)
            assertEquals(Effect.RequestUnlock, awaitItem())
        }
    }

    @Test
    fun `a start while the prompt is up doesn't ask twice`() = runTest {
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.Started)
            assertEquals(Effect.RequestUnlock, awaitItem())
            viewModel.onIntent(Intent.Stopped)
            viewModel.onIntent(Intent.Started)
            expectNoEvents()
        }
    }

    @Test
    fun `a cancelled prompt leaves the unlock button`() = runTest {
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.Started)
            assertEquals(Effect.RequestUnlock, awaitItem())
            viewModel.onIntent(Intent.UnlockFinished(UnlockResult.Cancelled))
            assertEquals(Gate.LOCKED, viewModel.state.value.gate)

            viewModel.onIntent(Intent.UnlockClicked)
            assertEquals(Effect.RequestUnlock, awaitItem())
        }
    }

    @Test
    fun `a failure shows the system message and stays locked`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.UnlockFinished(UnlockResult.Failed("Too many attempts")))

        assertEquals(Gate.LOCKED, viewModel.state.value.gate)
        assertEquals("Too many attempts", viewModel.state.value.error)
    }

    @Test
    fun `without a screen lock the gate explains and never prompts`() = runTest {
        secure = false
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.Started)
            viewModel.onIntent(Intent.UnlockClicked)
            expectNoEvents()
        }
        assertEquals(Gate.NO_SCREEN_LOCK, viewModel.state.value.gate)
    }

    @Test
    fun `a stop while the prompt is up doesn't relock, so the credential screen can unlock`() =
        runTest {
            val viewModel = viewModel()
            viewModel.effects.test {
                viewModel.onIntent(Intent.Started)
                assertEquals(Effect.RequestUnlock, awaitItem())
                viewModel.onIntent(Intent.Stopped)
                viewModel.onIntent(Intent.Started)
                viewModel.onIntent(Intent.UnlockFinished(UnlockResult.Success))
                expectNoEvents()
            }
            assertEquals(Gate.UNLOCKED, viewModel.state.value.gate)
        }

    @Test
    fun `a success arriving after a stop stays locked and the next start asks again`() = runTest {
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.Started)
            assertEquals(Effect.RequestUnlock, awaitItem())
            viewModel.onIntent(Intent.Stopped)
            viewModel.onIntent(Intent.UnlockFinished(UnlockResult.Success))
            assertEquals(Gate.LOCKED, viewModel.state.value.gate)

            viewModel.onIntent(Intent.Started)
            assertEquals(Effect.RequestUnlock, awaitItem())
        }
    }

    @Test
    fun `each unlock after a relock opens a new session`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.Started)
        viewModel.onIntent(Intent.UnlockFinished(UnlockResult.Success))
        val first = viewModel.state.value.session

        viewModel.onIntent(Intent.Stopped)
        viewModel.onIntent(Intent.Started)
        viewModel.onIntent(Intent.UnlockFinished(UnlockResult.Success))

        assertEquals(Gate.UNLOCKED, viewModel.state.value.gate)
        assertNotEquals(first, viewModel.state.value.session)
    }

    @Test
    fun `a tap on Unlock while the prompt is up doesn't ask twice`() = runTest {
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.Started)
            assertEquals(Effect.RequestUnlock, awaitItem())
            viewModel.onIntent(Intent.UnlockClicked)
            expectNoEvents()
        }
    }

    @Test
    fun `a prompt lost to a rotation is asked again on the next start`() = runTest {
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.Started)
            assertEquals(Effect.RequestUnlock, awaitItem())
            viewModel.onIntent(Intent.Recreated)
            viewModel.onIntent(Intent.Started)
            assertEquals(Effect.RequestUnlock, awaitItem())
        }
    }
}
