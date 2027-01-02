package com.syes.mgalery.navigation

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.navigation3.runtime.NavKey
import com.syes.mgalery.R
import com.syes.mgalery.domain.model.Album
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.model.MediaTypeFilter
import kotlinx.serialization.Serializable

@Serializable
data object OnboardingKey : NavKey

@Serializable
data object HomeKey : NavKey

@Serializable
data object SettingsKey : NavKey

@Serializable
data object BinKey : NavKey

@Serializable
data object TagsKey : NavKey

@Serializable
data class AlbumKey(val album: AlbumRef) : NavKey

@Serializable
data class ViewerKey(
    val album: AlbumRef,
    val mediaId: Long,
    /** The grid's type chip, so the viewer pages through the same list (default: no narrowing). */
    val type: MediaTypeRef = MediaTypeRef.All,
) : NavKey

@Serializable
data class DetailsKey(val mediaId: Long) : NavKey

/** The Tag picker sheet for a grid selection. */
@Serializable
data class TagPickerKey(val mediaIds: List<Long>) : NavKey

/** The Tag picker sheet over the viewer (its own key: light status-bar icons over black). */
@Serializable
data class ViewerTagsKey(val mediaId: Long) : NavKey

/** Serializable mirror of the domain [MediaTypeFilter] for keys. */
@Serializable
enum class MediaTypeRef { All, Photos, Videos }

fun MediaTypeRef.toFilter(): MediaTypeFilter = when (this) {
    MediaTypeRef.All -> MediaTypeFilter.All
    MediaTypeRef.Photos -> MediaTypeFilter.Photos
    MediaTypeRef.Videos -> MediaTypeFilter.Videos
}

fun MediaTypeFilter.toRef(): MediaTypeRef = when (this) {
    MediaTypeFilter.All -> MediaTypeRef.All
    MediaTypeFilter.Photos -> MediaTypeRef.Photos
    MediaTypeFilter.Videos -> MediaTypeRef.Videos
}

/** Serializable album reference for keys; the domain [MediaFilter] stays free of serialization. */
@Serializable
sealed interface AlbumRef {
    @Serializable
    data object All : AlbumRef

    @Serializable
    data object Favorites : AlbumRef

    @Serializable
    data class Folder(val bucketId: Long, val name: String) : AlbumRef

    /** Search results: the viewer pages through pictures carrying every one of [tagIds]. */
    @Serializable
    data class Tagged(val tagIds: List<Long>) : AlbumRef

    /** Veil Keys' Browse private: [tagId] null = every private picture (inclusive). */
    @Serializable
    data class Private(val tagId: Long?) : AlbumRef
}

fun AlbumRef.toFilter(): MediaFilter = when (this) {
    AlbumRef.All -> MediaFilter.All
    AlbumRef.Favorites -> MediaFilter.Favorites
    is AlbumRef.Folder -> MediaFilter.Folder(bucketId)
    is AlbumRef.Tagged -> MediaFilter.Tagged(tagIds.toSet())
    is AlbumRef.Private -> MediaFilter.Private(tagId)
}

fun Album.toRef(): AlbumRef = when (val albumFilter = filter) {
    MediaFilter.All -> AlbumRef.All
    MediaFilter.Favorites -> AlbumRef.Favorites
    is MediaFilter.Folder -> AlbumRef.Folder(albumFilter.bucketId, name.orEmpty())
    is MediaFilter.Tagged -> AlbumRef.Tagged(albumFilter.tagIds.sorted())
    is MediaFilter.Private -> AlbumRef.Private(albumFilter.tagId)
}

@Composable
fun AlbumRef.title(): String = when (this) {
    AlbumRef.All -> stringResource(R.string.album_all)
    AlbumRef.Favorites -> stringResource(R.string.album_favorites)
    is AlbumRef.Folder -> name
    is AlbumRef.Tagged -> stringResource(R.string.tab_search)
    is AlbumRef.Private -> stringResource(R.string.keys_tab_browse)
}
