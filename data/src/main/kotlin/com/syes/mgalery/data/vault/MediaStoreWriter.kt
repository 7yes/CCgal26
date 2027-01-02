package com.syes.mgalery.data.vault

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import com.syes.mgalery.domain.model.MediaType
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject

/** What a restored file should look like in MediaStore. */
data class NewMediaSpec(
    val displayName: String,
    val mimeType: String,
    val mediaType: MediaType,
    /** The ORIGINAL folder (e.g. `DCIM/Camera/`); the writer falls back when it is refused. */
    val relativePath: String?,
    val takenAtMillis: Long?,
)

/** A MediaStore row Veil inserted with IS_PENDING = 1 (so Veil owns it: no consent to delete). */
data class PendingMedia(val uri: String, val id: Long, val volume: String)

/**
 * Writes restored files into the public MediaStore. Blocking: call off the main thread. Failures
 * are [IOException]s.
 */
interface MediaStoreWriter {
    /**
     * Inserts a pending row (IS_PENDING = 1, DATE_TAKEN) at [NewMediaSpec.relativePath]; when
     * MediaStore refuses that path (illegal folder for the type, missing volume) it falls back to
     * `Pictures/Veil/` (images) or `Movies/Veil/` (videos). A duplicate name gets MediaStore's own
     * "(1)" suffix.
     */
    fun insertPending(spec: NewMediaSpec): PendingMedia

    /** The caller closes it. */
    fun openOutput(pending: PendingMedia): OutputStream

    /** Reads back what was written (the owner can read its pending row). The caller closes it. */
    fun openInput(pending: PendingMedia): InputStream

    /** Forces what was written to disk (fsync): the encrypted copy is deleted right after. */
    fun sync(pending: PendingMedia)

    /** IS_PENDING = 0: the file becomes visible to every app. */
    fun publish(pending: PendingMedia)

    /**
     * MediaProvider can drop DATE_TAKEN when a pending row is published: if the row does not report
     * [takenAtMillis] any more, sets it again and reads the row back. Never throws for a refusal.
     */
    fun restoreDateTaken(pending: PendingMedia, takenAtMillis: Long): DateRestore

    /** Deletes a row Veil inserted (pending or published); an already missing row is fine. */
    fun delete(uri: String)

    fun exists(uri: String): Boolean
}

/** What `restoreDateTaken` found and did. */
enum class DateRestore {
    /** The provider had dropped the date and the update put it back. */
    RESTORED,

    /** The provider dropped the date and ignored (or refused) the update. */
    IGNORED,

    /** Nothing to do: no date to restore, or the row already reported it. */
    NOT_NEEDED,
}

/** Free bytes on the shared storage a restored file is written to. */
fun interface ExternalSpace {
    fun usableBytes(): Long
}

class AndroidExternalSpace @Inject constructor() : ExternalSpace {
    @Suppress("DEPRECATION")
    override fun usableBytes(): Long = Environment.getExternalStorageDirectory().usableSpace
}

/** The real [MediaStoreWriter]: the primary external volume through the content resolver. */
class AndroidMediaStoreWriter @Inject constructor(@ApplicationContext context: Context) :
    MediaStoreWriter {
    private val resolver = context.contentResolver

    override fun insertPending(spec: NewMediaSpec): PendingMedia {
        val collection = when (spec.mediaType) {
            MediaType.Video -> MediaStore.Video.Media.getContentUri(
                MediaStore.VOLUME_EXTERNAL_PRIMARY,
            )

            MediaType.Image -> MediaStore.Images.Media.getContentUri(
                MediaStore.VOLUME_EXTERNAL_PRIMARY,
            )
        }
        for (path in candidatePaths(spec)) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, spec.displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, spec.mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, path)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
                spec.takenAtMillis?.let { put(MediaStore.MediaColumns.DATE_TAKEN, it) }
            }
            val uri = try {
                resolver.insert(collection, values)
            } catch (_: IllegalArgumentException) {
                null // Illegal folder for this type: try the next one.
            } catch (_: IllegalStateException) {
                null
            } catch (_: SecurityException) {
                null
            }
            if (uri != null) {
                return PendingMedia(
                    uri = uri.toString(),
                    id = ContentUris.parseId(uri),
                    volume = MediaStore.getVolumeName(uri),
                )
            }
        }
        throw IOException("MediaStore refused every folder")
    }

    override fun openOutput(pending: PendingMedia): OutputStream =
        resolver.openOutputStream(Uri.parse(pending.uri), "w")
            ?: throw FileNotFoundException("Cannot open the pending file")

    override fun openInput(pending: PendingMedia): InputStream =
        resolver.openInputStream(Uri.parse(pending.uri))
            ?: throw FileNotFoundException("Cannot read the pending file")

    override fun sync(pending: PendingMedia) {
        val descriptor = resolver.openFileDescriptor(Uri.parse(pending.uri), "rw")
            ?: throw FileNotFoundException("Cannot open the pending file")
        descriptor.use { it.fileDescriptor.sync() }
    }

    override fun restoreDateTaken(pending: PendingMedia, takenAtMillis: Long): DateRestore {
        val uri = Uri.parse(pending.uri)
        fun reported(): Boolean = resolver.query(
            uri,
            arrayOf(MediaStore.MediaColumns.DATE_TAKEN),
            null,
            null,
            null,
        )?.use { it.moveToFirst() && !it.isNull(0) && it.getLong(0) == takenAtMillis } == true
        return try {
            if (reported()) return DateRestore.NOT_NEEDED
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DATE_TAKEN, takenAtMillis)
            }
            resolver.update(uri, values, null, null)
            if (reported()) DateRestore.RESTORED else DateRestore.IGNORED
        } catch (_: SecurityException) {
            DateRestore.IGNORED
        } catch (_: IllegalArgumentException) {
            DateRestore.IGNORED
        }
    }

    override fun publish(pending: PendingMedia) {
        val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        // A row that is gone answers with a SecurityException on a real device ("no access").
        val updated = try {
            resolver.update(Uri.parse(pending.uri), values, null, null)
        } catch (_: SecurityException) {
            0
        }
        if (updated == 0) throw FileNotFoundException("The pending row is gone")
    }

    override fun delete(uri: String) {
        try {
            resolver.delete(Uri.parse(uri), null, null)
        } catch (_: IllegalArgumentException) {
            // Unknown row: already gone.
        } catch (_: SecurityException) {
            // A real MediaProvider answers "no access" for a row that no longer exists.
        }
    }

    override fun exists(uri: String): Boolean {
        val extras = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
        }
        return try {
            resolver.query(Uri.parse(uri), arrayOf(MediaStore.MediaColumns._ID), extras, null)
                ?.use { it.moveToFirst() } == true
        } catch (_: IllegalArgumentException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    internal companion object {
        const val FALLBACK_IMAGES = "Pictures/Veil/"
        const val FALLBACK_VIDEOS = "Movies/Veil/"

        /** The original folder first (when known), then the app's own folder for the type. */
        fun candidatePaths(spec: NewMediaSpec): List<String> {
            val fallback =
                if (spec.mediaType == MediaType.Video) FALLBACK_VIDEOS else FALLBACK_IMAGES
            return listOfNotNull(spec.relativePath?.takeIf { it.isNotBlank() }, fallback).distinct()
        }
    }
}
