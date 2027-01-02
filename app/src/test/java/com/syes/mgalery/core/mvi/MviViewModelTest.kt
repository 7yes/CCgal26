package com.syes.mgalery.core.mvi

import app.cash.turbine.test
import com.syes.mgalery.testing.MainDispatcherRule
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class MviViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private data class CounterState(val count: Int = 0) : UiState

    private sealed interface CounterIntent : UiIntent {
        data object Increment : CounterIntent
        data object Announce : CounterIntent
    }

    private data class Announced(val count: Int) : UiEffect

    private class CounterViewModel :
        MviViewModel<CounterState, CounterIntent, Announced>(CounterState()) {
        override fun handleIntent(intent: CounterIntent) {
            when (intent) {
                CounterIntent.Increment -> reduce { copy(count = count + 1) }
                CounterIntent.Announce -> emit(Announced(currentState.count))
            }
        }
    }

    @Test
    fun `intents reduce state`() = runTest {
        val viewModel = CounterViewModel()
        viewModel.state.test {
            assertEquals(0, awaitItem().count)
            viewModel.onIntent(CounterIntent.Increment)
            assertEquals(1, awaitItem().count)
        }
    }

    @Test
    fun `effects are delivered once`() = runTest {
        val viewModel = CounterViewModel()
        viewModel.onIntent(CounterIntent.Increment)
        viewModel.onIntent(CounterIntent.Announce)
        viewModel.effects.test {
            assertEquals(Announced(1), awaitItem())
            expectNoEvents()
        }
    }
}
