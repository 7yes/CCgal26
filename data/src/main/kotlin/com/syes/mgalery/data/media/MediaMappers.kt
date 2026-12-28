package com.syes.mgalery.data.media

import com.syes.mgalery.data.db.MediaEntity
import com.syes.mgalery.data.db.MediaWithFavorite
import com.syes.mgalery.data.db.toMediaType
import com.syes.mgalery.domain.model.MediaItem

internal fun MediaWithFavorite.toDomain(): MediaItem = media.toDomain(isFavorite, hasPrivateTags)

/** Width/height as displayed: MediaStore reports them before the EXIF rotation. */
internal fun MediaEntity.toDomain(
    isFavorite: Boolean,
    hasPrivateTags: Boolean = false,
): MediaItem {
    val rotated = orientation % 180 != 0
    return MediaItem(
        id = id,
        uri = uri,
        name = name,
        takenAt = sortKey,
        size = size,
        width = if (rotated) height else width,
        height = if (rotated) width else height,
        mimeType = mimeType,
        bucketId = bucketId,
        bucketName = bucketName,
        isFavorite = isFavorite,
        hasPrivateTags = hasPrivateTags,
        type = mediaType.toMediaType(),
        durationMs = durationMs,
        isVault = isVault,
    )
}
