package com.syes.mgalery.core.permission

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PartialBlockedTest {
    private fun blocked(
        askedBefore: Boolean = true,
        rationaleBefore: Boolean,
        rationaleNow: Boolean,
        missingCount: Int = 1,
        userSelectedGranted: Boolean = false,
    ) = isPartialBlocked(
        askedBefore,
        rationaleBefore,
        rationaleNow,
        missingCount,
        userSelectedGranted,
    )

    @Test
    fun firstDenialBecomesRationaleIsNotBlocked() =
        assertFalse(blocked(rationaleBefore = false, rationaleNow = true))

    @Test
    fun deniedTwiceIsBlocked() = assertTrue(blocked(rationaleBefore = true, rationaleNow = false))

    @Test
    fun dismissedWithoutRationaleChangeIsNotBlocked() =
        assertFalse(blocked(rationaleBefore = false, rationaleNow = false))

    @Test
    fun rationaleStillShowingIsNotBlocked() =
        assertFalse(blocked(rationaleBefore = true, rationaleNow = true))

    @Test
    fun userSelectedGrantedIsNeverBlocked() = assertFalse(
        blocked(rationaleBefore = true, rationaleNow = false, userSelectedGranted = true),
    )

    @Test
    fun bothMissingIsLeftToTheNonePath() {
        assertFalse(blocked(rationaleBefore = true, rationaleNow = false, missingCount = 2))
        assertFalse(blocked(rationaleBefore = true, rationaleNow = false, missingCount = 0))
    }

    @Test
    fun neverAskedIsNotBlocked() =
        assertFalse(blocked(askedBefore = false, rationaleBefore = true, rationaleNow = false))
}
