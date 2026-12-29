package com.syes.mgalery.data.vault

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.syes.mgalery.domain.model.MediaType
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The real reader, thumbnail maker and details reader on files this test app owns. */
@RunWith(AndroidJUnit4::class)
class OriginalIoRealTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val rig = RealStackRig(context)

    @After
    fun cleanUp() = rig.cleanUp()

    /** A real 1600x1200 JPEG with EXIF (camera, ISO, GPS). */
    private fun exifJpeg(): ByteArray {
        val bitmap = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888)
        for (x in 0 until 1600 step 40) {
            for (y in 0 until 1200 step 40) {
                bitmap.setPixel(x, y, Color.rgb(x % 255, y % 255, (x + y) % 255))
            }
        }
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
        bitmap.recycle()
        val file = File.createTempFile("veil_it_exif", ".jpg", context.cacheDir)
        try {
            file.writeBytes(out.toByteArray())
            ExifInterface(file).apply {
                setAttribute(ExifInterface.TAG_MAKE, "VeilMake")
                setAttribute(ExifInterface.TAG_MODEL, "VeilModel 9")
                setAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, "400")
                setLatLong(37.5, -122.25)
                saveAttributes()
            }
            return file.readBytes()
        } finally {
            file.delete()
        }
    }

    private fun indexed(uri: android.net.Uri) = runBlocking {
        assertTrue(
            rig.syncer.index(
                MediaStore.getVolumeName(uri),
                listOf(android.content.ContentUris.parseId(uri)),
            ),
        )
        checkNotNull(rig.db.mediaDao().get(android.content.ContentUris.parseId(uri)))
    }

    @Test
    fun readerThumbnailAndDetailsOfARealJpeg() {
        val bytes = exifJpeg()
        val uri = rig.insert("${rig.prefix}10.jpg", bytes)
        val entity = indexed(uri)

        assertArrayEquals(bytes, rig.reader.open(uri.toString()).use { it.readBytes() })

        val thumb = checkNotNull(rig.thumbnails.make(uri.toString(), MediaType.Image))
        val decoded = checkNotNull(BitmapFactory.decodeByteArray(thumb, 0, thumb.size))
        assertTrue(
            "thumbnail is ${decoded.width}x${decoded.height}",
            maxOf(decoded.width, decoded.height) <= 1024,
        )
        assertTrue(decoded.width > 0 && decoded.height > 0)
        decoded.recycle()

        val details = checkNotNull(rig.details.read(entity))
        assertEquals("VeilMake", details.make)
        assertEquals("VeilModel 9", details.model)
        assertEquals(400, details.iso)
        // GPS needs ACCESS_MEDIA_LOCATION, which this test app does not hold: null or exact.
        details.location?.let {
            assertEquals(37.5, it.latitude, 0.001)
            assertEquals(-122.25, it.longitude, 0.001)
        }
        assertEquals("${rig.prefix}10.jpg", details.name)
    }

    @Test
    fun undecodableBytesGiveANullThumbnailAndNoDetailsFailure() {
        val uri = rig.insert("${rig.prefix}11.jpg", ByteArray(4_000) { (it % 13).toByte() })
        val entity = indexed(uri)

        assertNull(rig.thumbnails.make(uri.toString(), MediaType.Image))
        // Never throws: details fall back to the index's own data.
        val details = rig.details.read(entity)
        if (details != null) {
            assertNull(details.make)
            assertNull(details.model)
        }
        assertNotNull(rig.reader.open(uri.toString()).use { it.readBytes() })
    }
}
