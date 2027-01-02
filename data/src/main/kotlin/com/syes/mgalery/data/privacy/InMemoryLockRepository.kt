package com.syes.mgalery.data.privacy

import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.domain.repository.LockRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Spec §5.3: the lock is never persisted, so a new process (or a crash) always starts locked. */
@Singleton
class InMemoryLockRepository @Inject constructor() : LockRepository {
    private val _state = MutableStateFlow(LockState.LOCKED)
    override val state: StateFlow<LockState> = _state.asStateFlow()

    private val _lockCount = MutableStateFlow(0L)
    override val lockCount: StateFlow<Long> = _lockCount.asStateFlow()

    // Counted before the state changes: whoever sees LOCKED also sees the new count.
    override fun set(state: LockState) {
        if (state == LockState.LOCKED) _lockCount.update { it + 1 }
        _state.value = state
    }
}
