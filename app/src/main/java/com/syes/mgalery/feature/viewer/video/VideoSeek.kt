package com.syes.mgalery.feature.viewer.video

import com.syes.mgalery.feature.grid.formatDuration

/** Slider position (0..1) for [positionMs] of [durationMs]; 0 while the length is unknown. */
fun seekFraction(positionMs: Long, durationMs: Long): Float =
    if (durationMs <= 0) 0f else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)

/** The playback position a slider [fraction] stands for, clamped to the video. */
fun positionForFraction(fraction: Float, durationMs: Long): Long =
    if (durationMs <= 0) 0L else (fraction.coerceIn(0f, 1f) * durationMs).toLong()

/** Elapsed / total label text, same format as the grid's duration badge. */
fun seekLabel(ms: Long): String = formatDuration(ms)
