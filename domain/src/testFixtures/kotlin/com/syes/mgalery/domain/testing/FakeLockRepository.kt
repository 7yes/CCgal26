package com.syes.mgalery.domain.testing

import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.domain.repository.LockRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class FakeLockRepository(initial: LockState = LockState.LOCKED) : LockRepository {
    private val _state = MutableStateFlow(initial)
    override val state: StateFlow<LockState> = _state.asStateFlow()

    override fun set(state: LockState) {
        _state.value = state
    }
}
