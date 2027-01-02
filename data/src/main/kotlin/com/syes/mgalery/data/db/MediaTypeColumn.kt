package com.syes.mgalery.data.db

import com.syes.mgalery.domain.model.MediaType
import com.syes.mgalery.domain.model.MediaTypeFilter

/** `media.mediaType` values: MediaStore's `MEDIA_TYPE_IMAGE` and `MEDIA_TYPE_VIDEO`. */
const val MEDIA_TYPE_IMAGE = 1
const val MEDIA_TYPE_VIDEO = 3

internal fun MediaType.toColumn(): Int = when (this) {
    MediaType.Image -> MEDIA_TYPE_IMAGE
    MediaType.Video -> MEDIA_TYPE_VIDEO
}

/** Rows written before videos (or with an unknown value) are pictures. */
internal fun Int.toMediaType(): MediaType =
    if (this == MEDIA_TYPE_VIDEO) MediaType.Video else MediaType.Image

/** The `:mediaType` argument of the DAO queries: null keeps pictures and videos together. */
internal fun MediaTypeFilter.toColumn(): Int? = when (this) {
    MediaTypeFilter.All -> null
    MediaTypeFilter.Photos -> MEDIA_TYPE_IMAGE
    MediaTypeFilter.Videos -> MEDIA_TYPE_VIDEO
}
