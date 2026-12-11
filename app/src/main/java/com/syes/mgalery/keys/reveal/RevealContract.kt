package com.syes.mgalery.keys.reveal

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.domain.model.Tag

object RevealContract {
    /** A private tag and whether Veil shows its photos once unlocked. */
    data class Row(val tag: Tag, val shown: Boolean)

    data class State(val loaded: Boolean = false, val rows: List<Row> = emptyList()) : UiState

    sealed interface Intent : UiIntent {
        data class ShownChanged(val tagId: Long, val shown: Boolean) : Intent
    }

    /** No one-off effects: every change shows in the state. */
    sealed interface Effect : UiEffect
}
