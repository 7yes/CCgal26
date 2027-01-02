package com.syes.mgalery.feature.details

import com.syes.mgalery.domain.model.GeoPoint
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DetailsFormatterTest {

    private val formatter = DetailsFormatter(Locale.US)

    @Test
    fun `aperture drops a trailing zero`() {
        assertEquals("f/1.8", formatter.aperture(1.8))
        assertEquals("f/2", formatter.aperture(2.0))
        assertEquals("f/2", formatter.aperture(1.96))
    }

    @Test
    fun `exposure uses fractions below one second`() {
        assertEquals("1/120 s", formatter.exposure(1.0 / 120))
        assertEquals("0.5 s", formatter.exposure(0.5))
        assertEquals("0.8 s", formatter.exposure(0.8))
        assertEquals("0.3 s", formatter.exposure(0.3))
        assertEquals("0.3 s", formatter.exposure(1.0 / 3))
        assertEquals("1/4 s", formatter.exposure(0.25))
        assertEquals("2 s", formatter.exposure(2.0))
        assertEquals("1.5 s", formatter.exposure(1.5))
    }

    @Test
    fun `resolution includes megapixels`() {
        assertEquals("4032 × 3024 (12.2 MP)", formatter.resolution(4032, 3024))
        assertEquals("4000 × 3000 (12 MP)", formatter.resolution(4000, 3000))
    }

    @Test
    fun `camera does not repeat the make`() {
        assertEquals("Google Pixel 8", formatter.camera("Google", "Pixel 8"))
        assertEquals("Google Pixel 8", formatter.camera("Google", "Google Pixel 8"))
        assertEquals("Pixel 8", formatter.camera(null, "Pixel 8"))
        assertNull(formatter.camera(null, null))
    }

    @Test
    fun `frame rate drops trailing zeros`() {
        assertEquals("30 fps", formatter.frameRate(30.0))
        assertEquals("29.97 fps", formatter.frameRate(29.97))
        assertEquals("59.94 fps", formatter.frameRate(59.94))
    }

    @Test
    fun `bitrate picks the unit`() {
        assertEquals("12.5 Mbps", formatter.bitrate(12_500_000))
        assertEquals("8 Mbps", formatter.bitrate(8_000_000))
        assertEquals("800 kbps", formatter.bitrate(800_000))
        assertEquals("500 bps", formatter.bitrate(500))
    }

    @Test
    fun `coordinates use five decimals`() {
        assertEquals("4.71100, -74.07210", formatter.coordinates(GeoPoint(4.711, -74.0721)))
    }

    @Test
    fun `coordinates ignore the locale's decimal separator`() {
        assertEquals(
            "4.71100, -74.07210",
            DetailsFormatter(Locale.GERMANY).coordinates(GeoPoint(4.711, -74.0721)),
        )
    }
}
