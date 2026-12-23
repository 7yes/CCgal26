package com.syes.mgalery.data.media

import com.syes.mgalery.domain.model.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VideoMetadataTest {

    @Test
    fun `parses an ISO 6709 location`() {
        assertEquals(GeoPoint(37.509, -122.054), parseIso6709("+37.5090-122.0540/"))
    }

    @Test
    fun `parses negative latitude and positive longitude`() {
        assertEquals(GeoPoint(-33.8688, 151.2093), parseIso6709("-33.8688+151.2093/"))
    }

    @Test
    fun `ignores an altitude suffix`() {
        assertEquals(GeoPoint(27.5916, 86.564), parseIso6709("+27.5916+086.5640+8850CRSWGS_84/"))
    }

    @Test
    fun `parses a string without the trailing slash`() {
        assertEquals(GeoPoint(1.5, 2.5), parseIso6709("+1.5+2.5"))
    }

    @Test
    fun `exactly 0, 0 means no location`() {
        assertNull(parseIso6709("+0.0000+0.0000/"))
        assertNull(parseIso6709("+00.0000-000.0000/"))
        assertEquals(GeoPoint(0.0, 10.0), parseIso6709("+0.0000+10.0000/"))
        assertEquals(GeoPoint(10.0, 0.0), parseIso6709("+10.0000+0.0000/"))
    }

    @Test
    fun `malformed locations are null`() {
        assertNull(parseIso6709(null))
        assertNull(parseIso6709(""))
        assertNull(parseIso6709("/"))
        assertNull(parseIso6709("garbage"))
        assertNull(parseIso6709("+37.5090"))
        assertNull(parseIso6709("37.5090-122.0540/"))
        assertNull(parseIso6709("+91.0000+010.0000/"))
        assertNull(parseIso6709("+10.0000+181.0000/"))
    }

    @Test
    fun `a rotation of 0 or 180 keeps the size`() {
        assertEquals(1920 to 1080, displaySize(1920, 1080, 0))
        assertEquals(1920 to 1080, displaySize(1920, 1080, 180))
    }

    @Test
    fun `a rotation of 90 or 270 swaps the size`() {
        assertEquals(1080 to 1920, displaySize(1920, 1080, 90))
        assertEquals(1080 to 1920, displaySize(1920, 1080, 270))
    }

    @Test
    fun `other rotations keep the size`() {
        assertEquals(1920 to 1080, displaySize(1920, 1080, 45))
        assertEquals(1920 to 1080, displaySize(1920, 1080, -1))
    }
}
