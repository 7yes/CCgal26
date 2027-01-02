package com.syes.mgalery.domain.testing

import com.syes.mgalery.domain.model.GeoPoint
import com.syes.mgalery.domain.model.MediaDetails
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.domain.model.MediaType

fun mediaItem(
    id: Long,
    takenAt: Long = id,
    bucketId: Long = 1,
    isFavorite: Boolean = false,
    type: MediaType = MediaType.Image,
    durationMs: Long? = null,
    isVault: Boolean = false,
): MediaItem {
    val video = type == MediaType.Video
    return MediaItem(
        id = id,
        // Vault rows carry the private scheme, as in the real index.
        uri = if (isVault) {
            "veil-vault://items/$id"
        } else {
            "content://media/external_primary/${if (video) "video" else "images"}/media/$id"
        },
        name = if (video) "VID_$id.mp4" else "IMG_$id.jpg",
        takenAt = takenAt,
        size = 1_000,
        width = 4_000,
        height = 3_000,
        mimeType = if (video) "video/mp4" else "image/jpeg",
        bucketId = bucketId,
        bucketName = "Camera",
        isFavorite = isFavorite,
        type = type,
        durationMs = durationMs,
        isVault = isVault,
    )
}

fun mediaDetails(location: GeoPoint? = null) = MediaDetails(
    name = "IMG_1.jpg",
    relativePath = "DCIM/Camera/",
    size = 2_500_000,
    width = 4_032,
    height = 3_024,
    mimeType = "image/jpeg",
    takenAt = 1_765_281_600_000,
    make = "Google",
    model = "Pixel 8",
    iso = 100,
    aperture = 1.8,
    exposureSeconds = 1.0 / 120,
    focalLengthMm = 6.9,
    location = location,
)

fun videoDetails(location: GeoPoint? = null) = MediaDetails(
    name = "VID_1.mp4",
    relativePath = "DCIM/Camera/",
    size = 98_000_000,
    width = 1_080,
    height = 1_920,
    mimeType = "video/mp4",
    takenAt = 1_765_281_600_000,
    make = null,
    model = null,
    iso = null,
    aperture = null,
    exposureSeconds = null,
    focalLengthMm = null,
    location = location,
    type = MediaType.Video,
    durationMs = 83_000,
    videoCodec = "video/avc",
    frameRate = 29.97,
    bitrate = 12_500_000,
)
