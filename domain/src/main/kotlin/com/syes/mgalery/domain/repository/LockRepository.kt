package com.syes.mgalery.domain.repository

import com.syes.mgalery.domain.model.LockState
import kotlinx.coroutines.flow.StateFlow

/** Veil's lock (spec §5.3): never persisted, LOCKED at the start of every process. */
interface LockRepository {
    val state: StateFlow<LockState>

    /**
     * How many times Veil was locked in this process, counting a lock while already locked (e.g.
     * leaving the app during the unlock prompt): anything begun before a lock can tell it's stale.
     */
    val lockCount: StateFlow<Long>

    fun set(state: LockState)
}
