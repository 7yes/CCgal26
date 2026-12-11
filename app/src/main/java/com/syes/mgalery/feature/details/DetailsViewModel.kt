package com.syes.mgalery.feature.details

import androidx.lifecycle.viewModelScope
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.domain.model.TagScope
import com.syes.mgalery.domain.usecase.media.GetMediaDetails
import com.syes.mgalery.domain.usecase.tag.ObserveMediaTags
import com.syes.mgalery.feature.details.DetailsContract.Effect
import com.syes.mgalery.feature.details.DetailsContract.Intent
import com.syes.mgalery.feature.details.DetailsContract.State
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

@HiltViewModel(assistedFactory = DetailsViewModel.Factory::class)
class DetailsViewModel @AssistedInject constructor(
    @Assisted mediaId: Long,
    getMediaDetails: GetMediaDetails,
    observeMediaTags: ObserveMediaTags,
) : MviViewModel<State, Intent, Effect>(State()) {

    init {
        viewModelScope.launch {
            val details = getMediaDetails(mediaId)
            reduce { copy(loading = false, details = details) }
        }
        // Regular tags only until M4 (private ones show only while unlocked and revealed).
        observeMediaTags(mediaId, TagScope.REGULAR)
            .onEach { tags -> reduce { copy(tags = tags) } }
            .launchIn(viewModelScope)
    }

    override fun handleIntent(intent: Intent) {
        when (intent) {
            Intent.OpenInMapsClicked ->
                currentState.details?.location?.let { emit(Effect.OpenMap(it)) }
        }
    }

    @AssistedFactory
    interface Factory {
        fun create(mediaId: Long): DetailsViewModel
    }
}
