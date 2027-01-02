package com.syes.mgalery.data.vault

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import com.syes.mgalery.domain.model.MediaType
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

/** A tiny MediaStore: images may live in DCIM/Pictures, videos in DCIM/Movies, like the real one. */
class FakeMediaProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun insert(uri: Uri, values: ContentValues?): Uri {
        val v = checkNotNull(values)
        val path = v.getAsString(MediaStore.MediaColumns.RELATIVE_PATH)
        val video = uri.pathSegments.contains("video")
        val allowed = if (video) listOf("DCIM/", "Movies/") else listOf("DCIM/", "Pictures/")
        require(allowed.any { path.startsWith(it) }) { "Primary directory not allowed: $path" }
        val id = nextId++
        rows[id] = ContentValues(v)
        return ContentUris.withAppendedId(uri, id)
    }

    override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<String>?): Int {
        // The real MediaProvider answers "no access" for a row that is gone.
        val row = rows[ContentUris.parseId(uri)] ?: throw SecurityException("no access to $uri")
        row.putAll(checkNotNull(values))
        return 1
    }

    override fun delete(uri: Uri, s: String?, a: Array<String>?): Int =
        if (rows.remove(ContentUris.parseId(uri)) != null) {
            1
        } else {
            throw SecurityException("no access to $uri")
        }

    override fun query(
        uri: Uri,
        projection: Array<String>?,
        selection: String?,
        selectionArgs: Array<String>?,
        sortOrder: String?,
    ): Cursor {
        val cursor = MatrixCursor(arrayOf(MediaStore.MediaColumns._ID))
        val id = ContentUris.parseId(uri)
        if (id in rows) cursor.addRow(arrayOf<Any>(id))
        return cursor
    }

    override fun getType(uri: Uri): String? = null

    companion object {
        var nextId = 1L
        val rows = linkedMapOf<Long, ContentValues>()
    }
}

@RunWith(RobolectricTestRunner::class)
class AndroidMediaStoreWriterTest {

    private lateinit var writer: AndroidMediaStoreWriter

    @Before
    fun setUp() {
        FakeMediaProvider.rows.clear()
        FakeMediaProvider.nextId = 1
        Robolectric.setupContentProvider(FakeMediaProvider::class.java, "media")
        writer = AndroidMediaStoreWriter(ApplicationProvider.getApplicationContext<Context>())
    }

    private fun spec(type: MediaType = MediaType.Image, path: String? = "DCIM/Camera/") =
        NewMediaSpec("IMG_1.jpg", "image/jpeg", type, path, 1_234L)

    private fun rowOf(pending: PendingMedia) = FakeMediaProvider.rows.getValue(pending.id)

    @Test
    fun `inserts a pending row at the original folder with the date taken`() {
        val pending = writer.insertPending(spec())

        val row = rowOf(pending)
        assertEquals("DCIM/Camera/", row.getAsString(MediaStore.MediaColumns.RELATIVE_PATH))
        assertEquals("IMG_1.jpg", row.getAsString(MediaStore.MediaColumns.DISPLAY_NAME))
        assertEquals("image/jpeg", row.getAsString(MediaStore.MediaColumns.MIME_TYPE))
        assertEquals(1, row.getAsInteger(MediaStore.MediaColumns.IS_PENDING))
        assertEquals(1_234L, row.getAsLong(MediaStore.MediaColumns.DATE_TAKEN))
        assertEquals(MediaStore.VOLUME_EXTERNAL_PRIMARY, pending.volume)
        assertEquals(ContentUris.parseId(Uri.parse(pending.uri)), pending.id)
    }

    @Test
    fun `an image whose folder MediaStore rejects falls back to Pictures Veil`() {
        val pending = writer.insertPending(spec(path = "Android/data/other.app/files/"))

        assertEquals(
            "Pictures/Veil/",
            rowOf(pending).getAsString(MediaStore.MediaColumns.RELATIVE_PATH),
        )
    }

    @Test
    fun `a video whose folder MediaStore rejects falls back to Movies Veil`() {
        val pending = writer.insertPending(spec(MediaType.Video, path = "Pictures/Trips/"))

        assertEquals(
            "Movies/Veil/",
            rowOf(pending).getAsString(MediaStore.MediaColumns.RELATIVE_PATH),
        )
    }

    @Test
    fun `an unknown or blank folder uses the fallback straight away`() {
        val none = writer.insertPending(spec(path = null))
        val blank = writer.insertPending(spec(path = "  "))

        assertEquals(
            "Pictures/Veil/",
            rowOf(none).getAsString(MediaStore.MediaColumns.RELATIVE_PATH),
        )
        assertEquals(
            "Pictures/Veil/",
            rowOf(blank).getAsString(MediaStore.MediaColumns.RELATIVE_PATH),
        )
    }

    @Test
    fun `a missing date taken is simply not set`() {
        val pending = writer.insertPending(spec().copy(takenAtMillis = null))

        assertFalse(rowOf(pending).containsKey(MediaStore.MediaColumns.DATE_TAKEN))
    }

    @Test
    fun `publish clears IS_PENDING and fails for a row that is gone`() {
        val pending = writer.insertPending(spec())

        writer.publish(pending)

        assertEquals(0, rowOf(pending).getAsInteger(MediaStore.MediaColumns.IS_PENDING))
        writer.delete(pending.uri)
        assertThrows(IOException::class.java) { writer.publish(pending) }
    }

    @Test
    fun `delete removes the row and tolerates one that is already gone`() {
        val pending = writer.insertPending(spec())
        assertTrue(writer.exists(pending.uri))

        writer.delete(pending.uri)
        writer.delete(pending.uri)

        assertFalse(writer.exists(pending.uri))
        assertTrue(FakeMediaProvider.rows.isEmpty())
    }
}
