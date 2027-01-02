package com.syes.mgalery.data.vault

import com.syes.mgalery.data.testing.mediaEntity
import com.syes.mgalery.domain.model.GeoPoint
import com.syes.mgalery.domain.model.MediaDetails
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class VaultMetaTest {
    private val full = VaultMeta(
        name = "Holiday.jpg",
        relativePath = "DCIM/Camera/",
        mimeType = "image/jpeg",
        takenAt = 1_700_000_000_000,
        width = 4_000,
        height = 3_000,
        durationMs = 12_345,
        make = "Acme",
        model = "Cam 1",
        iso = 200,
        aperture = 1.8,
        exposureSeconds = 0.008,
        focalLengthMm = 26.0,
        latitude = 37.5,
        longitude = -122.25,
        videoCodec = "video/avc",
        frameRate = 29.97,
        bitrate = 8_000_000,
        plainSize = 123_456,
        sha256 = "ab".repeat(32),
        originalName = "IMG_0001.jpg",
    )

    private fun required(extra: String = "") = (
        """{"v":1,"name":"a.jpg","mimeType":"image/jpeg","plainSize":5,"sha256":"00","originalName":"a.jpg"$extra}"""
        ).toByteArray()

    @Test
    fun `every field round trips`() {
        assertEquals(full, VaultMeta.fromJsonBytes(full.toJsonBytes()))
    }

    @Test
    fun `the version field is written`() {
        assertEquals(1, JSONObject(String(full.toJsonBytes())).getInt("v"))
    }

    @Test
    fun `unknown fields are ignored`() {
        val parsed = VaultMeta.fromJsonBytes(
            required(""","future":{"a":[1,2]},"v2only":"x""""),
        )

        assertEquals("a.jpg", parsed.name)
        assertEquals(5L, parsed.plainSize)
    }

    @Test
    fun `missing optional fields are null`() {
        val parsed = VaultMeta.fromJsonBytes(required())

        assertNull(parsed.relativePath)
        assertNull(parsed.takenAt)
        assertNull(parsed.width)
        assertNull(parsed.make)
        assertNull(parsed.iso)
        assertNull(parsed.latitude)
        assertNull(parsed.videoCodec)
        assertNull(parsed.bitrate)
    }

    @Test
    fun `explicit nulls are null`() {
        val parsed = VaultMeta.fromJsonBytes(required(""","make":null,"iso":null"""))

        assertNull(parsed.make)
        assertNull(parsed.iso)
    }

    @Test
    fun `a blob without the required fields is rejected`() {
        assertThrows(Exception::class.java) { VaultMeta.fromJsonBytes("{}".toByteArray()) }
        assertThrows(Exception::class.java) { VaultMeta.fromJsonBytes("nope".toByteArray()) }
    }

    @Test
    fun `non finite numbers are stored as absent`() {
        val parsed = VaultMeta.fromJsonBytes(
            full.copy(aperture = Double.NaN, frameRate = Double.POSITIVE_INFINITY).toJsonBytes(),
        )

        assertNull(parsed.aperture)
        assertNull(parsed.frameRate)
    }

    @Test
    fun `toString never shows the hash or any name`() {
        val text = full.toString()

        assertFalse(text.contains(full.sha256))
        assertFalse(text.contains("Holiday"))
        assertFalse(text.contains("DCIM"))
        assertFalse(text.contains("37.5"))
    }

    @Test
    fun `of builds the metadata from the row and the details`() {
        val row = mediaEntity(1, size = 100)
        val details = MediaDetails(
            name = "x",
            relativePath = "x",
            size = 1,
            width = 3_000,
            height = 4_000,
            mimeType = "image/jpeg",
            takenAt = 9,
            make = "Acme",
            model = null,
            iso = 100,
            aperture = null,
            exposureSeconds = null,
            focalLengthMm = null,
            location = GeoPoint(1.0, 2.0),
        )

        val meta = VaultMeta.of(row, details, 100, byteArrayOf(0x0a, 0xff.toByte()))

        assertEquals("IMG_1.jpg", meta.name)
        assertEquals("IMG_1.jpg", meta.originalName)
        assertEquals("DCIM/Camera/", meta.relativePath)
        assertEquals("image/jpeg", meta.mimeType)
        assertEquals("0aff", meta.sha256)
        assertEquals(100L, meta.plainSize)
        assertEquals("Acme", meta.make)
        assertEquals(1.0, meta.latitude)
        assertEquals(2.0, meta.longitude)
        assertEquals(3_000, meta.width)
    }

    @Test
    fun `of without details uses the row only`() {
        val row = mediaEntity(1, size = 100)

        val meta = VaultMeta.of(row, null, 100, ByteArray(1))

        assertNull(meta.make)
        assertNull(meta.latitude)
        assertEquals(row.width, meta.width)
        assertEquals(row.dateTaken, meta.takenAt)
    }

    @Test
    fun `of never invents a date for an original without one`() {
        val row = mediaEntity(1, size = 100).copy(dateTaken = null)

        // The reader's takenAt is the index's made-up sortKey: it must not reach the metadata.
        val meta = VaultMeta.of(row, null, 100, ByteArray(1))

        assertNull(meta.takenAt)
    }
}
