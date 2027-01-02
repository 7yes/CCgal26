package com.syes.mgalery.core.sync

/**
 * Single-flight state machine: at most one run at a time, and any requests that arrive during a run
 * collapse into one follow-up. Thread-safe; each decision is one critical section, so a request can
 * never slip between "should I run again?" and "I'm done".
 */
class SingleFlight {

    private val lock = Any()
    private var running = false
    private var again = false

    /** True when the caller must start a run; false when one is active and a follow-up was queued. */
    fun request(): Boolean = synchronized(lock) {
        if (running) {
            again = true
            false
        } else {
            running = true
            true
        }
    }

    /**
     * Called after each run. True when a request arrived meanwhile and the caller must run again;
     * false when the flight is over (released in the same critical section).
     */
    fun finished(): Boolean = synchronized(lock) {
        if (again) {
            again = false
            true
        } else {
            running = false
            false
        }
    }

    /** Releases the flight after a failure or cancellation, dropping any queued follow-up. */
    fun abort() {
        synchronized(lock) {
            running = false
            again = false
        }
    }
}
