package com.syes.mgalery.domain.repository

import com.syes.mgalery.domain.model.LockState
import kotlinx.coroutines.flow.StateFlow

/** Veil's lock (spec §5.3): never persisted, LOCKED at the start of every process. */
interface LockRepository {
    val state: StateFlow<LockState>

    fun set(state: LockState)
}
