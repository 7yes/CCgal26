package com.syes.mgalery.core.vault

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Whether the Veil Keys biometric gate is open right now (in memory only, process-wide). Set by
 * the Keys gate when the prompt succeeds and cleared wherever Keys relocks. Veil Keys is a
 * separate activity with its own gate, so this is what lets the vault know Keys is unlocked.
 */
@Singleton
class KeysSession @Inject constructor() {
    private val _isOpen = MutableStateFlow(false)
    val isOpenFlow: StateFlow<Boolean> = _isOpen

    val isOpen: Boolean get() = _isOpen.value

    fun open() {
        _isOpen.value = true
    }

    fun close() {
        _isOpen.value = false
    }
}
