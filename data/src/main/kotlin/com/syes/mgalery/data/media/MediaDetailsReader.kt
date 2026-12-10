package com.syes.mgalery.data.media

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.syes.mgalery.data.db.MediaEntity
import com.syes.mgalery.domain.model.GeoPoint
import com.syes.mgalery.domain.model.MediaDetails
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** Blocking: call off the main thread. */
class MediaDetailsReader @Inject constructor(@ApplicationContext private val context: Context) {
    fun read(entity: MediaEntity): MediaDetails {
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
