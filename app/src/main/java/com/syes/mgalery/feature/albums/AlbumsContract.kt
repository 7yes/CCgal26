package com.syes.mgalery.feature.albums

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.domain.model.Album
import com.syes.mgalery.domain.model.Albums

object AlbumsContract {
    /** [albums] is null until the first load; [binCount] feeds the Recycle bin tile's badge. */
    data class State(val albums: Albums? = null, val binCount: Int = 0) : UiState

    sealed interface Intent : UiIntent {
        data class AlbumClicked(val album: Album) : Intent
        data object BinClicked : Intent
    }

    sealed interface Effect : UiEffect {
        data class OpenAlbum(val album: Album) : Effect
        data object OpenBin : Effect
    }
}
