package com.syes.mgalery.feature.viewer

import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.core.trash.TrashActions
import com.syes.mgalery.core.trash.TrashMessage
import com.syes.mgalery.core.vault.VaultDeleter
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.domain.model.MediaTypeFilter
import com.syes.mgalery.domain.model.ShareItem
import com.syes.mgalery.domain.usecase.media.GetMediaPosition
import com.syes.mgalery.domain.usecase.media.ObservePagedMedia
import com.syes.mgalery.domain.usecase.media.ToggleFavorite
import com.syes.mgalery.feature.viewer.ViewerContract.Effect
import com.syes.mgalery.feature.viewer.ViewerContract.Intent
import com.syes.mgalery.feature.viewer.ViewerContract.State
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@HiltViewModel(assistedFactory = ViewerViewModel.Factory::class)
class ViewerViewModel @AssistedInject constructor(
    @Assisted filter: MediaFilter,
    @Assisted mediaId: Long,
    @Assisted type: MediaTypeFilter,
    observePagedMedia: ObservePagedMedia,
    getMediaPosition: GetMediaPosition,
    private val toggleFavorite: ToggleFavorite,
    private val trashActions: TrashActions,
    private val vaultDeleter: VaultDeleter,
) : MviViewModel<State, Intent, Effect>(State()) {

    /** Same order as the grid; the first page loads around the opened picture. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val photos: Flow<PagingData<MediaItem>> = state
        .map { it.initialPage }
        .filterNotNull()
        .distinctUntilChanged()
        .flatMapLatest { position -> observePagedMedia(filter, startAt = position, type = type) }
        .cachedIn(viewModelScope)

    init {
        viewModelScope.launch {
            val position = getMediaPosition(filter, mediaId, type)
            if (position == null) emit(Effect.Close) else reduce { copy(initialPage = position) }
        }
    }

    override fun handleIntent(intent: Intent) {
        when (intent) {
            Intent.ToggleChrome -> reduce { copy(chromeVisible = !chromeVisible) }

            is Intent.ToggleFavorite ->
                viewModelScope.launch { toggleFavorite(listOf(intent.media.id)) }

            // Vault items are shared through plan Task 19; until then nothing reaches MediaStore.
            is Intent.ShareClicked -> if (intent.media.isVault) {
                emit(Effect.ShowMessage(TrashMessage.NotAvailableForPrivate))
            } else {
                emit(Effect.Share(listOf(ShareItem(intent.media.uri, intent.media.mimeType))))
            }

            is Intent.TagsClicked -> emit(Effect.OpenTags(intent.media.id))

            is Intent.DetailsClicked -> emit(Effect.OpenDetails(intent.media.id))

            // The pager drops the picture when Room invalidates; the last one closes the viewer. A
            // vault item is erased for good after a confirmation (no bin, no Undo, Task 18): the
            // pager then lands on the neighbouring picture, or the viewer closes when none is left.
            is Intent.DeleteClicked -> if (intent.media.isVault) {
                reduce { copy(confirmDeleteId = intent.media.id) }
            } else {
                launchConsent { trashActions.moveToTrash(listOf(intent.media.id)) }
            }

            Intent.VaultDeleteDismissed -> reduce { copy(confirmDeleteId = null) }

            Intent.VaultDeleteConfirmed -> {
                // Cleared first, so a double tap deletes once.
                val id = currentState.confirmDeleteId ?: return
                reduce { copy(confirmDeleteId = null) }
                viewModelScope.launch {
                    vaultDeleter.delete(listOf(id)).message?.let { emit(Effect.ShowMessage(it)) }
                }
            }

            is Intent.ConsentResult -> viewModelScope.launch {
                trashActions.onResult(intent.granted)?.let { emit(Effect.ShowMessage(it)) }
            }

            is Intent.UndoTrash -> launchConsent { trashActions.restore(intent.mediaIds) }

            Intent.ListEmptied -> emit(Effect.Close)
        }
    }

    private fun launchConsent(request: suspend () -> ConsentRequest?) {
        viewModelScope.launch { request()?.let { emit(Effect.LaunchConsent(it)) } }
    }

    @AssistedFactory
    interface Factory {
        fun create(filter: MediaFilter, mediaId: Long, type: MediaTypeFilter): ViewerViewModel
    }
}
