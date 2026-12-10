package com.syes.mgalery.feature.albums

import androidx.lifecycle.viewModelScope
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.domain.usecase.media.ObserveAlbums
import com.syes.mgalery.feature.albums.AlbumsContract.Effect
import com.syes.mgalery.feature.albums.AlbumsContract.Intent
import com.syes.mgalery.feature.albums.AlbumsContract.State
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

@HiltViewModel
class AlbumsViewModel @Inject constructor(observeAlbums: ObserveAlbums) :
    MviViewModel<State, Intent, Effect>(State()) {

    init {
        observeAlbums()
            .onEach { albums -> reduce { copy(albums = albums) } }
            .launchIn(viewModelScope)
    }

    override fun handleIntent(intent: Intent) {
        when (intent) {
            is Intent.AlbumClicked -> emit(Effect.OpenAlbum(intent.album))
        }
    }
}
