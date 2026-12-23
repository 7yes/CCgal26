package com.syes.mgalery.feature.grid

import java.util.Locale

private const val MS_PER_SECOND = 1_000L
private const val SECONDS_PER_MINUTE = 60L
private const val SECONDS_PER_HOUR = 3_600L

/** `m:ss`, or `h:mm:ss` from one hour; rounds down to whole seconds, and non-positive shows `0:00`. */
fun formatDuration(ms: Long): String {
    val total = (ms / MS_PER_SECOND).coerceAtLeast(0)
    val hours = total / SECONDS_PER_HOUR
    val minutes = total % SECONDS_PER_HOUR / SECONDS_PER_MINUTE
    val seconds = total % SECONDS_PER_MINUTE
    return if (hours > 0) {
        String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.ROOT, "%d:%02d", minutes, seconds)
    }
}

/** The badge text: null (just the play glyph) when the duration is unknown or zero. */
fun durationLabel(ms: Long?): String? = ms?.takeIf { it > 0 }?.let(::formatDuration)
