package com.syes.mgalery.keys.gate

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.core.privacy.UnlockResult

object KeysGateContract {
    enum class Gate { LOCKED, UNLOCKED, NO_SCREEN_LOCK }

    /**
     * [error] is the system's message after a failed prompt (lockout included). [session] is new
     * on every unlock and never repeats across processes: the unlocked content is keyed on it, so
     * state saved before a process death is never restored into a later unlock (Decision 14).
     */
    data class State(
        val gate: Gate = Gate.LOCKED,
        val error: String? = null,
        val session: Long = 0,
    ) : UiState

    sealed interface Intent : UiIntent {
        /** `KeysActivity.onCreate` with saved state: a prompt that was up lost its callback. */
        data object Recreated : Intent

        /** `KeysActivity.onStart`: every foreground asks again (spec §3.5). */
        data object Started : Intent

        /** `KeysActivity.onStop`, not for a rotation: relock. */
        data object Stopped : Intent

        data object UnlockClicked : Intent
        data class UnlockFinished(val result: UnlockResult) : Intent
    }

    sealed interface Effect : UiEffect {
        data object RequestUnlock : Effect
    }
}
