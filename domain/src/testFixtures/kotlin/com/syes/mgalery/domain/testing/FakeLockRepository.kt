package com.syes.mgalery.domain.testing

import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.domain.repository.LockRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class FakeLockRepository(initial: LockState = LockState.LOCKED) : LockRepository {
    private val _state = MutableStateFlow(initial)
    override val state: StateFlow<LockState> = _state.asStateFlow()

    private val _lockCount = MutableStateFlow(0L)
    override val lockCount: StateFlow<Long> = _lockCount.asStateFlow()

    override fun set(state: LockState) {
        if (state == LockState.LOCKED) _lockCount.update { it + 1 }
        _state.value = state
    }
}
