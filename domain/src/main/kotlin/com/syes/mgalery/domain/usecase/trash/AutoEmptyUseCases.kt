package com.syes.mgalery.domain.usecase.trash

import com.syes.mgalery.domain.policy.AutoEmptyPolicy
import com.syes.mgalery.domain.repository.AutoEmptyRepository
import com.syes.mgalery.domain.repository.AutoEmptyScheduler
import java.time.Clock
import javax.inject.Inject

/** The app left the foreground: start the grace period (spec §5.4 step 1). */
class OnAppBackgrounded @Inject constructor(
    private val repository: AutoEmptyRepository,
    private val scheduler: AutoEmptyScheduler,
    private val clock: Clock,
) {
    suspend operator fun invoke() {
        repository.setLeftAt(clock.millis())
        scheduler.schedule(AutoEmptyPolicy.GRACE_PERIOD_MILLIS)
    }
}

/**
 * The app came back (spec §5.4 step 2): cancels the background job and returns true when the
 * grace period has passed, i.e. the bin must be auto-emptied now.
 */
class OnAppForegrounded @Inject constructor(
    private val repository: AutoEmptyRepository,
    private val scheduler: AutoEmptyScheduler,
    private val clock: Clock,
) {
    suspend operator fun invoke(): Boolean {
        scheduler.cancel()
        val leftAt = repository.leftAt() ?: return false
        repository.clearLeftAt()
        return AutoEmptyPolicy.shouldEmpty(leftAt, clock.millis())
    }
}
