package com.syes.mgalery.data.vault

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import android.util.Size
import com.syes.mgalery.data.db.MediaEntity
import com.syes.mgalery.data.media.MediaDetailsReader
import com.syes.mgalery.domain.model.MediaDetails
import com.syes.mgalery.domain.model.MediaType
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import javax.inject.Inject

/**
 * The unredacted original cannot be read without ACCESS_MEDIA_LOCATION: MediaProvider would hand
 * out a copy without its GPS tags (same size, so it would verify against itself) and the original
 * would then be deleted. The move waits (job stays QUEUED) until the permission is granted.
 */
class LocationAccessNeededException : Exception("ACCESS_MEDIA_LOCATION is needed")

/** Opens the bytes of an original picture or video. The caller closes the stream. */
interface OriginalReader {
    /**
     * Whether [open] can hand out the unredacted original right now (ACCESS_MEDIA_LOCATION held).
     * The worker asks BEFORE it starts a foreground pass, so a missing permission costs neither a
     * notification nor a retry.
     */
    fun canReadOriginals(): Boolean

    /**
     * Throws an [java.io.IOException] (e.g. [FileNotFoundException]) when it cannot be opened, and
     * a [LocationAccessNeededException] when only a redacted stream would be available.
     */
    fun open(uri: String): InputStream
}

/** Makes a small JPEG (about 512 px) of an original, or null when it cannot. */
interface ThumbnailMaker {
    fun make(uri: String, type: MediaType): ByteArray?
}

/** Optional details (EXIF, GPS, codec) of an original; null when unreadable. Never fatal. */
fun interface OriginalDetails {
    fun read(original: MediaEntity): MediaDetails?
}

/** The points of the move-in pipeline after which [MoveProbe.reached] is called. */
enum class MoveStep { COPIED, METADATA, THUMBNAIL, VERIFIED, FILES_COMMITTED, DB_COMMITTED }

/**
 * Called after each [MoveStep]. Does nothing in production; tests throw from it to simulate a
 * process death at that point (the mover only catches expected I/O and key failures, so such an
 * exception leaves the journal and files exactly as a crash would).
 */
fun interface MoveProbe {
    fun reached(step: MoveStep)
}

class NoOpMoveProbe @Inject constructor() : MoveProbe {
    override fun reached(step: MoveStep) = Unit
}

/** The points of the move-out pipeline after which [MoveOutProbe.reached] is called. */
enum class MoveOutStep { INSERTED, WRITTEN, VERIFIED, PUBLISHED, INDEXED, FINISHED }

/** Like [MoveProbe] for the move-out: tests throw from it to simulate a crash at that point. */
fun interface MoveOutProbe {
    fun reached(step: MoveOutStep)
}

class NoOpMoveOutProbe @Inject constructor() : MoveOutProbe {
    override fun reached(step: MoveOutStep) = Unit
}

/**
 * Reads the UNREDACTED original through the content resolver (`setRequireOriginal`), so GPS EXIF
 * survives the copy. No silent fallback: a redacted copy would verify against itself and the
 * original (the only complete one) would be deleted. Without ACCESS_MEDIA_LOCATION it throws
 * [LocationAccessNeededException]; with it, a refusal is an [IOException].
 */
class AndroidOriginalReader internal constructor(
    private val context: Context,
    private val canReadLocation: () -> Boolean,
) : OriginalReader {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        context,
        {
            context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        },
    )

    override fun canReadOriginals(): Boolean = canReadLocation()

    override fun open(uri: String): InputStream {
        if (!canReadLocation()) throw LocationAccessNeededException()
        return try {
            context.contentResolver
                .openInputStream(MediaStore.setRequireOriginal(Uri.parse(uri)))
                ?: throw FileNotFoundException("Cannot open original")
        } catch (e: IOException) {
            throw e
        } catch (e: SecurityException) {
            // Not wrapped: the mover maps it to ORIGINAL_UNAVAILABLE (a grant that does not cover it).
            throw e
        } catch (e: Exception) {
            throw IOException("The unredacted original is not available", e)
        }
    }
}

/** MediaStore's own thumbnail (a decoded, rotated frame for videos), re-encoded as JPEG. */
class AndroidThumbnailMaker @Inject constructor(@ApplicationContext private val context: Context) :
    ThumbnailMaker {
    override fun make(uri: String, type: MediaType): ByteArray? = try {
        val bitmap = context.contentResolver.loadThumbnail(
            Uri.parse(uri),
            Size(THUMBNAIL_PX, THUMBNAIL_PX),
            null,
        )
        try {
            ByteArrayOutputStream().use { out ->
                if (bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) {
                    out.toByteArray()
                } else {
                    null
                }
            }
        } finally {
            bitmap.recycle()
        }
    } catch (_: Exception) {
        null
    }

    private companion object {
        const val THUMBNAIL_PX = 512
        const val JPEG_QUALITY = 85
    }
}

/** Reuses [MediaDetailsReader] (EXIF for photos, MediaMetadataRetriever for videos). */
class AndroidOriginalDetails @Inject constructor(private val reader: MediaDetailsReader) :
    OriginalDetails {
    override fun read(original: MediaEntity): MediaDetails? = try {
        reader.read(original)
    } catch (_: Exception) {
        null
    }
}
