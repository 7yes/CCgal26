package com.syes.mgalery.core.permission

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationBlockedTest {

    @Test
    fun `never asked is not blocked even though no rationale is on offer`() {
        // API 33+: a never-asked permission and a permanently denied one both say "no rationale".
        assertFalse(isLocationBlocked(granted = false, askedBefore = false, rationale = false))
    }

    @Test
    fun `asked before with no rationale on offer is blocked`() {
        assertTrue(isLocationBlocked(granted = false, askedBefore = true, rationale = false))
    }

    @Test
    fun `asked before with the rationale still on offer is not blocked`() {
        assertFalse(isLocationBlocked(granted = false, askedBefore = true, rationale = true))
    }

    @Test
    fun `without an activity nothing can be asked so settings is the way`() {
        assertTrue(isLocationBlocked(granted = false, askedBefore = false, rationale = null))
    }

    @Test
    fun `a grant is never blocked`() {
        assertFalse(isLocationBlocked(granted = true, askedBefore = true, rationale = false))
        assertFalse(isLocationBlocked(granted = true, askedBefore = true, rationale = null))
    }
}
