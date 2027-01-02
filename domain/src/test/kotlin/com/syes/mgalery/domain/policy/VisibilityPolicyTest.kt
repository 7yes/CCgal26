package com.syes.mgalery.domain.policy

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VisibilityPolicyTest {

    private val ana = 10L
    private val house = 11L

    @Test
    fun `a picture without private tags is always visible`() {
        assertTrue(VisibilityPolicy.isVisible(emptySet(), emptySet()))
        assertTrue(VisibilityPolicy.isVisible(emptySet(), setOf(ana)))
    }

    @Test
    fun `nothing private shows while nothing is revealed`() {
        assertFalse(VisibilityPolicy.isVisible(setOf(ana), emptySet()))
    }

    @Test
    fun `spec example - selection ana shows ana but not ana plus house`() {
        val revealed = setOf(ana)
        assertTrue(VisibilityPolicy.isVisible(setOf(ana), revealed))
        assertFalse(VisibilityPolicy.isVisible(setOf(ana, house), revealed))
    }

    @Test
    fun `every private tag revealed shows the picture`() {
        assertTrue(VisibilityPolicy.isVisible(setOf(ana, house), setOf(ana, house, 12L)))
    }

    @Test
    fun `browsing all private matches any private tag`() {
        assertTrue(PrivateBrowserPolicy.matches(setOf(ana), filterTagId = null))
        assertFalse(PrivateBrowserPolicy.matches(emptySet(), filterTagId = null))
    }

    @Test
    fun `browsing one tag is inclusive of other private tags`() {
        assertTrue(PrivateBrowserPolicy.matches(setOf(ana, house), filterTagId = house))
        assertFalse(PrivateBrowserPolicy.matches(setOf(ana), filterTagId = house))
    }
}
