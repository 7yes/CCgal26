package com.syes.mgalery.data.media

import com.syes.mgalery.domain.model.GeoPoint

private val ISO_6709 =
    Regex("""^([+-]\d+(?:\.\d+)?)([+-]\d+(?:\.\d+)?)(?:[+-]\d+(?:\.\d+)?)?(?:CRS\w*)?/?$""")

private const val MAX_LATITUDE = 90.0
private const val MAX_LONGITUDE = 180.0

/**
 * Parses an ISO 6709 string such as `+37.5090-122.0540/` (an altitude and CRS suffix are ignored).
 * Null when malformed or out of range.
 */
fun parseIso6709(value: String?): GeoPoint? {
    val match = ISO_6709.matchEntire(value?.trim().orEmpty()) ?: return null
    val latitude = match.groupValues[1].toDoubleOrNull() ?: return null
    val longitude = match.groupValues[2].toDoubleOrNull() ?: return null
    // Some cameras write exactly 0, 0 for "no GPS"; that is Null Island, not a location.
    if (latitude == 0.0 && longitude == 0.0) return null
    return if (latitude in -MAX_LATITUDE..MAX_LATITUDE &&
        longitude in -MAX_LONGITUDE..MAX_LONGITUDE
    ) {
        GeoPoint(latitude, longitude)
    } else {
        null
    }
}

/** Width and height as displayed: a video recorded rotated by 90 or 270 degrees swaps them. */
fun displaySize(width: Int, height: Int, rotationDegrees: Int): Pair<Int, Int> =
    if (rotationDegrees == 90 || rotationDegrees == 270) height to width else width to height
