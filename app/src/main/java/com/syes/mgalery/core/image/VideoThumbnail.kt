package com.syes.mgalery.core.image

/**
 * Frame a video thumbnail is taken from: ~1 s in skips fade-ins and black first frames. The
 * retriever clamps to the last frame when the clip is shorter.
 */
const val VIDEO_FRAME_MICROS = 1_000_000L

/** Short edge, in px, of a decoded video frame; same cap as photo thumbnails. */
const val VIDEO_THUMBNAIL_PX = 512

/**
 * Whether a MediaStore content URI belongs to the Video collection. The single place that tells
 * videos from photos for thumbnails: album covers carry only a URI, no media type.
 */
fun isVideoUri(uri: String): Boolean = uri.contains("/video/media/")
