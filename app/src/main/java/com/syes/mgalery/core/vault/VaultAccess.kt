package com.syes.mgalery.core.vault

import com.syes.mgalery.data.vault.VaultGate
import com.syes.mgalery.di.ApplicationScope
import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.domain.repository.LockRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn

/**
 * The vault's access gate: open while EITHER Veil is unlocked OR the Veil Keys gate is open.
 *
 * [isOpen] reads the two in-memory StateFlows directly (never blocks, safe from any thread, and
 * never stale: it does not depend on a collector having caught up). [isOpenFlow] is for observers.
 */
@Singleton
class VaultAccess @Inject constructor(
    private val lock: LockRepository,
    private val keys: KeysSession,
    @ApplicationScope scope: CoroutineScope,
) : VaultGate {
    override fun isOpen(): Boolean = lock.state.value == LockState.UNLOCKED || keys.isOpen

    val isOpenFlow: StateFlow<Boolean> = combine(lock.state, keys.isOpenFlow) { veil, keysOpen ->
        veil == LockState.UNLOCKED || keysOpen
    }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, isOpen())
}
