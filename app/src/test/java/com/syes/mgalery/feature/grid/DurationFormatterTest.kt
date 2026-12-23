package com.syes.mgalery.feature.grid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DurationFormatterTest {

    @Test
    fun `zero and negative show 0 colon 00`() {
        assertEquals("0:00", formatDuration(0))
        assertEquals("0:00", formatDuration(-5_000))
    }

    @Test
    fun `rounds down to whole seconds`() {
        assertEquals("0:00", formatDuration(999))
        assertEquals("0:59", formatDuration(59_999))
        assertEquals("59:59", formatDuration(3_599_999))
    }

    @Test
    fun `minutes and seconds`() {
        assertEquals("0:59", formatDuration(59_000))
        assertEquals("1:00", formatDuration(60_000))
        assertEquals("1:23", formatDuration(83_000))
    }

    @Test
    fun `hours from one hour`() {
        assertEquals("1:00:00", formatDuration(3_600_000))
        assertEquals("10:00:00", formatDuration(36_000_000))
        assertEquals("1:01:01", formatDuration(3_661_000))
    }

    @Test
    fun `the badge label is empty without a real duration`() {
        assertNull(durationLabel(null))
        assertNull(durationLabel(0))
        assertEquals("0:00", durationLabel(999))
        assertEquals("1:23", durationLabel(83_000))
    }
}
