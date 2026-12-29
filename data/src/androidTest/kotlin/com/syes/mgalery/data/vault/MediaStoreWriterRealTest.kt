package com.syes.mgalery.data.vault

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.syes.mgalery.domain.model.MediaType
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The real [AndroidMediaStoreWriter] against the emulator's MediaProvider. */
@RunWith(AndroidJUnit4::class)
class MediaStoreWriterRealTest {
    private val rig = RealStackRig(ApplicationProvider.getApplicationContext())
    private val writer = rig.writer
    private val taken = 1_600_000_000_000L

    @After
    fun cleanUp() = rig.cleanUp()

    private fun spec(
        n: Int,
        path: String? = "Pictures/VeilIt/",
        type: MediaType = MediaType.Image,
    ) = NewMediaSpec(
        displayName = "${rig.prefix}$n.jpg",
        mimeType = "image/jpeg",
        mediaType = type,
        relativePath = path,
        takenAtMillis = taken,
    )

    @Test
    fun pendingThenPublishMakesTheRowVisibleWithItsMetadata() {
        val pending = writer.insertPending(spec(1))
        val bytes = rig.plainJpeg()
        writer.openOutput(pending).use { it.write(bytes) }
        val before = checkNotNull(rig.rows().firstOrNull { it.id == pending.id })
        assertEquals(1, before.pending)

        // The pending row keeps DATE_TAKEN. Android surprise: publishing scans the file and
        // resets DATE_TAKEN to what the bytes say (EXIF), so a file without an EXIF date ends
        // with none, and neither a combined nor a later update restores it.
        assertEquals(taken, before.dateTaken)

        writer.publish(pending)

        val row = checkNotNull(rig.rows().firstOrNull { it.id == pending.id })
        assertEquals(0, row.pending)
        assertEquals("${rig.prefix}1.jpg", row.name)
        assertEquals("image/jpeg", row.mime)
        assertEquals("Pictures/VeilIt/", row.relativePath)
        assertEquals(bytes.size.toLong(), row.size)
        assertEquals(bytes.size, writer.openInput(pending).use { it.readBytes() }.size)
    }

    @Test
    fun anIllegalFolderFallsBackToPicturesVeil() {
        val illegal = writer.insertPending(spec(2, path = "Documents/Veil/x"))
        val other = writer.insertPending(spec(3, path = "Android/media/com.other.app/"))

        assertEquals("Pictures/Veil/", rig.rows().first { it.id == illegal.id }.relativePath)
        val otherPath = checkNotNull(rig.rows().first { it.id == other.id }.relativePath)
        assertTrue(
            "never inside another app's directory, was $otherPath",
            !otherPath.startsWith("Android/media/com.other.app"),
        )
    }

    @Test
    fun aSecondInsertWithTheSameNameGetsASuffixAndBothRowsExist() {
        // Android surprise: a second PENDING insert of the same name and folder returns the SAME
        // row, so the duplicate is only renamed once the first one is published.
        val first = writer.insertPending(spec(4))
        writer.openOutput(first).use { it.write(rig.plainJpeg()) }
        writer.publish(first)
        val second = writer.insertPending(spec(4))
        writer.openOutput(second).use { it.write(rig.plainJpeg()) }
        writer.publish(second)
        assertTrue(first.id != second.id)

        val names = rig.rows().associate { it.id to it.name }
        assertEquals("${rig.prefix}4.jpg", names[first.id])
        assertNotNull(names[second.id])
        assertTrue("names: $names", names[second.id]!!.endsWith("(1).jpg"))
        assertTrue(writer.exists(first.uri) && writer.exists(second.uri))
    }

    @Test
    fun deleteRemovesPendingAndPublishedRowsAndToleratesAMissingOne() {
        val pending = writer.insertPending(spec(5))
        val published = writer.insertPending(spec(6))
        writer.openOutput(published).use { it.write(ByteArray(10)) }
        writer.publish(published)
        assertTrue(writer.exists(pending.uri) && writer.exists(published.uri))

        writer.delete(pending.uri)
        writer.delete(published.uri)

        assertFalse(writer.exists(pending.uri))
        assertFalse(writer.exists(published.uri))
        writer.delete(pending.uri)
        assertTrue(rig.rows().isEmpty())
    }

    @Test
    fun aVideoFallsBackToMoviesVeil() {
        val video = writer.insertPending(
            NewMediaSpec("${rig.prefix}7.mp4", "video/mp4", MediaType.Video, "Pictures/x/", taken),
        )
        try {
            assertTrue(writer.exists(video.uri))
            assertTrue(video.uri.contains("/video/"))
        } finally {
            writer.delete(video.uri)
        }
    }
}
