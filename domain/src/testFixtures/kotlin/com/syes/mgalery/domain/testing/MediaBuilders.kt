package com.syes.mgalery.domain.testing

import com.syes.mgalery.domain.model.GeoPoint
import com.syes.mgalery.domain.model.MediaDetails
import com.syes.mgalery.domain.model.MediaItem

fun mediaItem(id: Long, takenAt: Long = id, bucketId: Long = 1, isFavorite: Boolean = false) =
    MediaItem(
        id = id,
        uri = "content://media/external_primary/images/media/$id",
        name = "IMG_$id.jpg",
        takenAt = takenAt,
        size = 1_000,
        width = 4_000,
        height = 3_000,
        mimeType = "image/jpeg",
        bucketId = bucketId,
        bucketName = "Camera",
        isFavorite = isFavorite,
    )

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
