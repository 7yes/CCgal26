package com.syes.mgalery.domain.policy

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoEmptyPolicyTest {

    private val leftAt = 1_000_000L

    @Test
    fun `coming back within the grace period keeps the bin`() {
        assertFalse(
            AutoEmptyPolicy.shouldEmpty(leftAt, leftAt + AutoEmptyPolicy.GRACE_PERIOD_MILLIS - 1),
        )
    }

    @Test
    fun `exactly five minutes away empties it`() {
        assertTrue(AutoEmptyPolicy.shouldEmpty(leftAt, leftAt + 5 * 60 * 1_000))
    }

    @Test
    fun `a clock moved backwards never empties it`() {
        assertFalse(AutoEmptyPolicy.shouldEmpty(leftAt, leftAt - 10 * 60 * 1_000))
    }
}
