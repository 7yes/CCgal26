package com.syes.mgalery.feature.albums

import androidx.lifecycle.viewModelScope
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.domain.usecase.media.ObserveAlbums
import com.syes.mgalery.domain.usecase.trash.ObserveTrashCount
import com.syes.mgalery.feature.albums.AlbumsContract.Effect
import com.syes.mgalery.feature.albums.AlbumsContract.Intent
import com.syes.mgalery.feature.albums.AlbumsContract.State
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

@HiltViewModel
class AlbumsViewModel @Inject constructor(
    observeAlbums: ObserveAlbums,
    observeTrashCount: ObserveTrashCount,
) : MviViewModel<State, Intent, Effect>(State()) {

    init {
        combine(observeAlbums(), observeTrashCount()) { albums, binCount ->
            State(albums, binCount)
        }
            .onEach { loaded -> reduce { loaded } }
            .launchIn(viewModelScope)
    }

    override fun handleIntent(intent: Intent) {
        when (intent) {
            is Intent.AlbumClicked -> emit(Effect.OpenAlbum(intent.album))
            Intent.BinClicked -> emit(Effect.OpenBin)
        }
    }
}
