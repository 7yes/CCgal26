package com.syes.mgalery.core.sync

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SingleFlightTest {

    private val flight = SingleFlight()

    @Test
    fun `the first request starts a run`() {
        assertTrue(flight.request())
    }

    @Test
    fun `a request during a run queues one follow-up instead of starting another`() {
        assertTrue(flight.request())
        assertFalse(flight.request())
        assertFalse(flight.request())

        assertTrue(flight.finished())
        assertFalse(flight.finished())
    }

    @Test
    fun `finishing without a queued request ends the flight`() {
        assertTrue(flight.request())

        assertFalse(flight.finished())
    }

    @Test
    fun `a request after the flight ended starts a new run`() {
        flight.request()
        flight.finished()

        assertTrue(flight.request())
    }

    @Test
    fun `a request between the last check and the end is never lost`() {
        flight.request()
        assertFalse(flight.finished())

        // finished() both decided to stop and released the flight atomically, so this starts anew.
        assertTrue(flight.request())
    }

    @Test
    fun `abort releases the flight and drops the queued follow-up`() {
        flight.request()
        flight.request()

        flight.abort()

        assertTrue(flight.request())
        assertFalse(flight.finished())
    }
}
