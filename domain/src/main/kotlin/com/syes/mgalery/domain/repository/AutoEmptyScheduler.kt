package com.syes.mgalery.domain.repository

/** The background auto-empty job (one at a time; scheduling again replaces it). */
interface AutoEmptyScheduler {
    fun schedule(delayMillis: Long)

    fun cancel()
}
