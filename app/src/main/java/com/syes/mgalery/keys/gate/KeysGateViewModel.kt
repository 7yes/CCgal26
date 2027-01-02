package com.syes.mgalery.keys.gate

import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.core.privacy.DeviceSecurity
import com.syes.mgalery.core.privacy.UnlockResult
import com.syes.mgalery.core.vault.KeysSession
import com.syes.mgalery.keys.gate.KeysGateContract.Effect
import com.syes.mgalery.keys.gate.KeysGateContract.Gate
import com.syes.mgalery.keys.gate.KeysGateContract.Intent
import com.syes.mgalery.keys.gate.KeysGateContract.State
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.random.Random

/**
 * Veil Keys' own lock (spec §3.5): BiometricPrompt on every start, relock on every stop. It never
 * touches Veil's lock. Activity-scoped, so a rotation keeps it open.
 */
@HiltViewModel
class KeysGateViewModel @Inject constructor(
    private val deviceSecurity: DeviceSecurity,
    private val keysSession: KeysSession,
) : MviViewModel<State, Intent, Effect>(State()) {

    /**
     * A prompt is up. If the system's credential screen ever stops and restarts Keys, that must
     * neither relock under it nor ask a second time, and a second tap on Unlock must not stack a
     * second prompt. A rotation drops the prompt's callback ([Intent.Recreated] clears this), so
     * the next start asks again.
     */
    private var prompting = false

    /**
     * Between `onStart` and `onStop`. A Success only unlocks in the foreground: one arriving after
     * a stop is dropped and the next start asks again. The device-credential path still works:
     * minSdk 35 shows the PIN inside the system prompt, and where a separate credential screen
     * stops Keys (API ≤ 29), its result arrives after `onStart`.
     */
    private var inForeground = false

    override fun handleIntent(intent: Intent) {
        when (intent) {
            Intent.Recreated -> prompting = false

            Intent.Started -> {
                inForeground = true
                if (currentState.gate != Gate.UNLOCKED && !prompting) requestUnlock()
            }

            Intent.Stopped -> {
                inForeground = false
                // The vault closes on every stop, prompt or not (it is only ever open while UNLOCKED).
                keysSession.close()
                if (!prompting) reduce { copy(gate = Gate.LOCKED, error = null) }
            }

            Intent.UnlockClicked -> if (!prompting) requestUnlock()

            is Intent.UnlockFinished -> {
                prompting = false
                when (val result = intent.result) {
                    UnlockResult.Success -> if (inForeground) unlock()
                    UnlockResult.Cancelled -> Unit
                    is UnlockResult.Failed -> reduce { copy(error = result.message) }
                }
            }
        }
    }

    private fun unlock() {
        val session = generateSequence { Random.nextLong() }.first { it != currentState.session }
        reduce { copy(gate = Gate.UNLOCKED, error = null, session = session) }
        keysSession.open()
    }

    // Activity finished (not a rotation): never leave the vault open behind a dead gate.
    override fun onCleared() {
        keysSession.close()
        super.onCleared()
    }

    private fun requestUnlock() {
        // Spec §3.4, §7: no secure lock screen, no private features.
        keysSession.close()
        if (!deviceSecurity.canUnlock()) {
            reduce { copy(gate = Gate.NO_SCREEN_LOCK) }
            return
        }
        reduce { copy(gate = Gate.LOCKED) }
        prompting = true
        emit(Effect.RequestUnlock)
    }
}
