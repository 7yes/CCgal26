package com.syes.mgalery.core.mvi

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Marker for immutable screen state. */
interface UiState

/** Marker for user/system intents sent to a ViewModel. */
interface UiIntent

/** Marker for one-off events (navigation, snackbars, launching system UI). */
interface UiEffect

/**
 * MVI base: the screen state is a single [StateFlow], [onIntent] is the only input,
 * and effects are delivered exactly once through a buffered channel.
 */
abstract class MviViewModel<S : UiState, I : UiIntent, E : UiEffect>(
    initialState: S,
) : ViewModel() {

    private val _state = MutableStateFlow(initialState)
    val state: StateFlow<S> = _state.asStateFlow()

    private val _effects = Channel<E>(Channel.BUFFERED)
    val effects: Flow<E> = _effects.receiveAsFlow()

    protected val currentState: S get() = _state.value

    fun onIntent(intent: I) = handleIntent(intent)

    protected abstract fun handleIntent(intent: I)

    protected fun reduce(block: S.() -> S) = _state.update(block)

    protected fun emit(effect: E) {
        viewModelScope.launch { _effects.send(effect) }
    }
}
