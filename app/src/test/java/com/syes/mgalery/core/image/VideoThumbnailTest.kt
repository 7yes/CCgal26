package com.syes.mgalery.core.image

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoThumbnailTest {

    @Test
    fun `video collection uri is a video`() {
        assertTrue(isVideoUri("content://media/external/video/media/42"))
    }

    @Test
    fun `images collection uri is not a video`() {
        assertFalse(isVideoUri("content://media/external/images/media/42"))
    }

    @Test
    fun `volume qualified video uri is a video`() {
        assertTrue(isVideoUri("content://media/external_primary/video/media/7"))
    }

    @Test
    fun `frame is requested at one second`() {
        assertEquals(1_000_000L, VIDEO_FRAME_MICROS)
    }
}
