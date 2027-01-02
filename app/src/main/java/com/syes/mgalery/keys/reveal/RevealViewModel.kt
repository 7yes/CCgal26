package com.syes.mgalery.keys.reveal

import androidx.lifecycle.viewModelScope
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.domain.model.TagScope
import com.syes.mgalery.domain.usecase.privacy.ObserveRevealSelection
import com.syes.mgalery.domain.usecase.privacy.SetTagRevealed
import com.syes.mgalery.domain.usecase.tag.ObserveTags
import com.syes.mgalery.keys.reveal.RevealContract.Effect
import com.syes.mgalery.keys.reveal.RevealContract.Intent
import com.syes.mgalery.keys.reveal.RevealContract.Row
import com.syes.mgalery.keys.reveal.RevealContract.State
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

/** Spec §3.5 Show in Veil: one switch per private tag edits the persisted reveal selection. */
@HiltViewModel
class RevealViewModel @Inject constructor(
    observeTags: ObserveTags,
    observeRevealSelection: ObserveRevealSelection,
    private val setTagRevealed: SetTagRevealed,
) : MviViewModel<State, Intent, Effect>(State()) {

    init {
        combine(observeTags(TagScope.PRIVATE), observeRevealSelection()) { tags, selection ->
            tags.map { Row(it, shown = it.id in selection) }
        }
            .onEach { rows -> reduce { copy(loaded = true, rows = rows) } }
            .launchIn(viewModelScope)
    }

    override fun handleIntent(intent: Intent) {
        when (intent) {
            is Intent.ShownChanged ->
                viewModelScope.launch { setTagRevealed(intent.tagId, intent.shown) }
        }
    }
}
