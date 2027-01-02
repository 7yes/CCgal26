package com.syes.mgalery.domain.policy

/** Spec §3.2: the bin is auto-emptied once the app has been away for the whole grace period. */
object AutoEmptyPolicy {
    const val GRACE_PERIOD_MILLIS: Long = 5 * 60 * 1_000L

    /** True when [now] is at least the grace period after [leftAt]; a clock moved backwards never empties. */
    fun shouldEmpty(leftAt: Long, now: Long): Boolean = now - leftAt >= GRACE_PERIOD_MILLIS
}
