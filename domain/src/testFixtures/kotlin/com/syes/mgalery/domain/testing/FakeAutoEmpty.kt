package com.syes.mgalery.domain.testing

import com.syes.mgalery.domain.repository.AutoEmptyRepository
import com.syes.mgalery.domain.repository.AutoEmptyScheduler

class FakeAutoEmptyRepository : AutoEmptyRepository {
    var stored: Long? = null

    override suspend fun leftAt(): Long? = stored

    override suspend fun setLeftAt(epochMillis: Long) {
        stored = epochMillis
    }

    override suspend fun clearLeftAt() {
        stored = null
    }
}

class FakeAutoEmptyScheduler : AutoEmptyScheduler {
    var scheduledDelay: Long? = null
        private set
    var cancelCount = 0
        private set

    override fun schedule(delayMillis: Long) {
        scheduledDelay = delayMillis
    }

    override fun cancel() {
        cancelCount++
        scheduledDelay = null
    }
}
