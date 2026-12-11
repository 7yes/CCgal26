package com.syes.mgalery.data.privacy

import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.domain.repository.LockRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Spec §5.3: the lock is never persisted, so a new process (or a crash) always starts locked. */
@Singleton
class InMemoryLockRepository @Inject constructor() : LockRepository {
    private val _state = MutableStateFlow(LockState.LOCKED)
    override val state: StateFlow<LockState> = _state.asStateFlow()

    override fun set(state: LockState) {
        _state.value = state
    }
}
