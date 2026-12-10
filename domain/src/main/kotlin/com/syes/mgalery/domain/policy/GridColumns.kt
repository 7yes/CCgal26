package com.syes.mgalery.domain.policy

/** Photo grid density bounds; pinch changes it one step at a time. */
object GridColumns {
    const val MIN = 2
    const val MAX = 6
    const val DEFAULT = 4

    fun clamp(columns: Int): Int = columns.coerceIn(MIN, MAX)
}
