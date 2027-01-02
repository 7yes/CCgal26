package com.syes.mgalery.domain.testing

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** A settable UTC clock for tests. */
class TestClock(var now: Instant = Instant.EPOCH) : Clock() {
    override fun getZone(): ZoneId = ZoneOffset.UTC

    override fun withZone(zone: ZoneId): Clock = this

    override fun instant(): Instant = now

    fun advanceBy(millis: Long) {
        now = now.plusMillis(millis)
    }
}
