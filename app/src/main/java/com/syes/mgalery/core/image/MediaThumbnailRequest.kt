package com.syes.mgalery.core.image

import coil3.PlatformContext
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.size.Size
import coil3.video.videoFrameMicros

/**
 * The Coil request of a grid-style thumbnail. Photos come from MediaStore's cached thumbnails;
 * videos (told apart by URI, see [isVideoUri]) are decoded by Coil's video decoder at a frame ~1 s in.
 * A vault item, photo or video, always shows its encrypted JPEG thumbnail through the vault fetcher
 * (see [vaultThumbnailRequest]): never a video frame, never MediaStore.
 */
fun mediaThumbnailRequest(
    context: PlatformContext,
    uri: String,
    memoryCacheKey: String?,
): ImageRequest {
    vaultThumbnailUri(uri)?.let { return vaultThumbnailRequest(context, it, memoryCacheKey) }
    val builder = ImageRequest.Builder(context).memoryCacheKey(memoryCacheKey)
    if (isVideoUri(uri)) {
        builder.data(uri)
            .size(Size(VIDEO_THUMBNAIL_PX, VIDEO_THUMBNAIL_PX))
            .videoFrameMicros(VIDEO_FRAME_MICROS)
    } else {
        builder.data(MediaThumbnail(uri))
    }
    return builder.build()
}

/**
 * The request for a vault item's encrypted thumbnail ([thumbUri] from [vaultThumbnailUri]). The disk
 * cache is off explicitly as well (the interceptor enforces it for every vault request anyway).
 */
fun vaultThumbnailRequest(
    context: PlatformContext,
    thumbUri: String,
    memoryCacheKey: String?,
): ImageRequest = ImageRequest.Builder(context)
    .data(thumbUri)
    .memoryCacheKey(memoryCacheKey)
    .diskCachePolicy(CachePolicy.DISABLED)
    .build()
