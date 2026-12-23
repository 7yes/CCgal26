package com.syes.mgalery.feature.viewer.video

import org.junit.Assert.assertEquals
import org.junit.Test

class VideoSeekTest {

    @Test
    fun `fraction is position over duration`() {
        assertEquals(0.25f, seekFraction(positionMs = 2_500, durationMs = 10_000), 0.0001f)
    }

    @Test
    fun `fraction is zero while the duration is unknown`() {
        assertEquals(0f, seekFraction(positionMs = 5_000, durationMs = 0), 0f)
    }

    @Test
    fun `fraction is clamped to the slider range`() {
        assertEquals(1f, seekFraction(positionMs = 12_000, durationMs = 10_000), 0f)
        assertEquals(0f, seekFraction(positionMs = -5, durationMs = 10_000), 0f)
    }

    @Test
    fun `position for a fraction scales by the duration`() {
        assertEquals(7_500L, positionForFraction(0.75f, durationMs = 10_000))
    }

    @Test
    fun `position for a fraction is clamped to the video`() {
        assertEquals(10_000L, positionForFraction(1.5f, durationMs = 10_000))
        assertEquals(0L, positionForFraction(-0.5f, durationMs = 10_000))
    }

    @Test
    fun `position is zero while the duration is unknown`() {
        assertEquals(0L, positionForFraction(0.5f, durationMs = 0))
    }

    @Test
    fun `labels use the shared duration format`() {
        assertEquals("0:05", seekLabel(5_000))
        assertEquals("1:01:05", seekLabel(3_665_000))
    }
}
