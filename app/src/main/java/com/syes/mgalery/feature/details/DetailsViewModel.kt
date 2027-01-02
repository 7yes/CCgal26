package com.syes.mgalery.feature.details

import androidx.lifecycle.viewModelScope
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.core.privacy.PrivacyMode
import com.syes.mgalery.core.privacy.isVaultId
import com.syes.mgalery.domain.model.TagScope
import com.syes.mgalery.domain.usecase.media.GetMediaDetails
import com.syes.mgalery.domain.usecase.privacy.ObserveMediaHidden
import com.syes.mgalery.domain.usecase.privacy.ObserveVisibleMediaTags
import com.syes.mgalery.domain.usecase.tag.ObserveMediaTags
import com.syes.mgalery.feature.details.DetailsContract.Effect
import com.syes.mgalery.feature.details.DetailsContract.Intent
import com.syes.mgalery.feature.details.DetailsContract.State
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

@HiltViewModel(assistedFactory = DetailsViewModel.Factory::class)
class DetailsViewModel @AssistedInject constructor(
    @Assisted private val mediaId: Long,
    @Assisted mode: PrivacyMode,
    private val getMediaDetails: GetMediaDetails,
    observeMediaTags: ObserveMediaTags,
    observeVisibleMediaTags: ObserveVisibleMediaTags,
    observeMediaHidden: ObserveMediaHidden,
) : MviViewModel<State, Intent, Effect>(
    State(
        hidden = if (mode == PrivacyMode.VEIL) null else false,
        storedEncrypted = isVaultId(mediaId),
    ),
) {

    /** The details load; in Veil only while the picture is known to be visible. */
    private var loadJob: Job? = null

    init {
        val tags = when (mode) {
            PrivacyMode.VEIL -> observeVisibleMediaTags(mediaId)
            PrivacyMode.KEYS -> observeMediaTags(mediaId, TagScope.ALL)
        }
        tags.onEach { list -> reduce { copy(tags = list) } }.launchIn(viewModelScope)
        if (mode == PrivacyMode.VEIL) {
            // Nothing about a hidden picture is loaded or kept, not even for a moment.
            observeMediaHidden(mediaId)
                .onEach { hidden ->
                    if (hidden) {
                        loadJob?.cancel()
                        loadJob = null
                        reduce { copy(hidden = true, loading = true, details = null) }
                    } else {
                        reduce { copy(hidden = false) }
                        loadDetails()
                    }
                }
                .launchIn(viewModelScope)
        } else {
            loadDetails()
        }
    }

    private fun loadDetails() {
        if (loadJob != null) return
        loadJob = viewModelScope.launch {
            val details = getMediaDetails(mediaId)
            reduce { copy(loading = false, details = details) }
        }
    }

    override fun handleIntent(intent: Intent) {
        when (intent) {
            Intent.OpenInMapsClicked -> {
                if (currentState.hidden != false) return
                currentState.details?.location?.let { emit(Effect.OpenMap(it)) }
            }
        }
    }

    @AssistedFactory
    interface Factory {
        fun create(mediaId: Long, mode: PrivacyMode): DetailsViewModel
    }
}
