package com.syes.mgalery.data.media

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.syes.mgalery.data.db.MediaEntity
import com.syes.mgalery.data.db.toMediaType
import com.syes.mgalery.domain.model.GeoPoint
import com.syes.mgalery.domain.model.MediaDetails
import com.syes.mgalery.domain.model.MediaType
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** Blocking: call off the main thread. */
class MediaDetailsReader @Inject constructor(@ApplicationContext private val context: Context) {
    fun read(entity: MediaEntity): MediaDetails = when (entity.mediaType.toMediaType()) {
        MediaType.Video -> readVideo(entity)
        MediaType.Image -> readPhoto(entity)
    }

    private fun readPhoto(entity: MediaEntity): MediaDetails {
        val exif = openExif(Uri.parse(entity.uri))
        val rotated = entity.orientation % 180 != 0
        return MediaDetails(
            name = entity.name,
            relativePath = entity.relativePath,
            size = entity.size,
            width = if (rotated) entity.height else entity.width,
            height = if (rotated) entity.width else entity.height,
            mimeType = entity.mimeType,
            takenAt = entity.sortKey,
            make = exif?.text(ExifInterface.TAG_MAKE),
            model = exif?.text(ExifInterface.TAG_MODEL),
            iso = exif?.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0)?.takeIf {
                it >
                    0
            },
            aperture = exif?.positive(ExifInterface.TAG_F_NUMBER),
            exposureSeconds = exif?.positive(ExifInterface.TAG_EXPOSURE_TIME),
            focalLengthMm = exif?.positive(ExifInterface.TAG_FOCAL_LENGTH),
            location = exif?.latLong?.let { (latitude, longitude) ->
                GeoPoint(latitude, longitude)
            },
        )
    }

    /**
     * Videos carry no EXIF: the container is read once with [MediaMetadataRetriever] (never during the
     * sync). When it fails, the Room size and duration stay and the rest shows "Not available".
     */
    private fun readVideo(entity: MediaEntity): MediaDetails {
        val uri = Uri.parse(entity.uri)
        val meta = readVideoMetadata(uri)
        val size = meta?.size ?: (entity.width to entity.height)
        return MediaDetails(
            name = entity.name,
            relativePath = entity.relativePath,
            size = entity.size,
            width = size.first,
            height = size.second,
            mimeType = entity.mimeType,
            takenAt = entity.sortKey,
            make = null,
            model = null,
            iso = null,
            aperture = null,
            exposureSeconds = null,
            focalLengthMm = null,
            location = meta?.location,
            type = MediaType.Video,
            durationMs = meta?.durationMs ?: entity.durationMs,
            videoCodec = meta?.codec,
            frameRate = meta?.frameRate,
            bitrate = meta?.bitrate,
        )
    }

    private class VideoMetadata(
        val size: Pair<Int, Int>?,
        val durationMs: Long?,
        val codec: String?,
        val frameRate: Double?,
        val bitrate: Long?,
        val location: GeoPoint?,
    )

    private fun readVideoMetadata(uri: Uri): VideoMetadata? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            fun key(code: Int) = retriever.extractMetadata(code)
            val width = key(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
            val height = key(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
            val rotation =
                key(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            VideoMetadata(
                size = if (width != null && height != null && width > 0 && height > 0) {
                    displaySize(width, height, rotation)
                } else {
                    null
                },
                durationMs = key(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                    ?.takeIf { it > 0 },
                codec = videoTrackMime(uri) ?: key(MediaMetadataRetriever.METADATA_KEY_MIMETYPE),
                frameRate = key(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
                    ?.toDoubleOrNull()?.takeIf { it > 0 },
                bitrate = key(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()
                    ?.takeIf { it > 0 },
                location = parseIso6709(key(MediaMetadataRetriever.METADATA_KEY_LOCATION)),
            )
        } catch (e: Exception) {
            null
        } finally {
            retriever.release()
        }
    }

    /** The first video track's mime type (e.g. video/avc); null when it can't be read. */
    private fun videoTrackMime(uri: Uri): String? {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(context, uri, null)
            (0 until extractor.trackCount)
                .mapNotNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) }
                .firstOrNull { it.startsWith("video/") }
        } catch (e: Exception) {
            null
        } finally {
            extractor.release()
        }
    }

    /** Null when the file can't be read; every EXIF field then shows "Not available". */
    private fun openExif(uri: Uri): ExifInterface? {
        val canReadLocation =
            context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        // The original carries GPS; if it can't be opened, the redacted file still has camera data.
        val sources = if (canReadLocation) {
            listOf(
                MediaStore.setRequireOriginal(uri),
                uri,
            )
        } else {
            listOf(uri)
        }
        for (source in sources) {
            try {
                context.contentResolver.openInputStream(source)?.use { return ExifInterface(it) }
            } catch (e: Exception) {
                // Unreadable: try the next source.
            }
        }
        return null
    }

    private fun ExifInterface.text(tag: String): String? = getAttribute(tag)?.trim()?.takeIf {
        it.isNotEmpty()
    }

    private fun ExifInterface.positive(tag: String): Double? = getAttributeDouble(tag, 0.0).takeIf {
        it >
            0.0
    }
}
