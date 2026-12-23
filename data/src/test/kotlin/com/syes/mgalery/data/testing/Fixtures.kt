package com.syes.mgalery.data.testing

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.syes.mgalery.data.db.MEDIA_TYPE_IMAGE
import com.syes.mgalery.data.db.MediaEntity
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.db.mediaFingerprint
import com.syes.mgalery.data.sync.MediaRow
import com.syes.mgalery.domain.model.MediaType

const val PRIMARY = "external_primary"

fun inMemoryDatabase(): VeilDatabase = Room.inMemoryDatabaseBuilder(
    ApplicationProvider.getApplicationContext<Context>(),
    VeilDatabase::class.java,
)
    .addCallback(VeilDatabase.SeedCallback)
    .allowMainThreadQueries()
    .build()

fun mediaEntity(
    id: Long,
    sortKey: Long = id * 1_000,
    bucketId: Long = 1,
    bucketName: String = "Camera",
    isTrashed: Boolean = false,
    isAvailable: Boolean = true,
    volumeName: String = PRIMARY,
    size: Long = 1_000,
    mediaType: Int = MEDIA_TYPE_IMAGE,
    durationMs: Long? = null,
    mimeType: String = "image/jpeg",
) = MediaEntity(
    id = id,
    volumeName = volumeName,
    uri = "content://media/$volumeName/images/media/$id",
    name = "IMG_$id.jpg",
    dateTaken = sortKey,
    dateAdded = sortKey / 1_000,
    sortKey = sortKey,
    size = size,
    width = 4_000,
    height = 3_000,
    mimeType = mimeType,
    bucketId = bucketId,
    bucketName = bucketName,
    relativePath = "DCIM/Camera/",
    orientation = 0,
    isTrashed = isTrashed,
    dateExpires = null,
    isAvailable = isAvailable,
    fingerprint = mediaFingerprint(size, 4_000, 3_000),
    mediaType = mediaType,
    durationMs = durationMs,
)

fun mediaRow(
    id: Long,
    generation: Long = id,
    volumeName: String = PRIMARY,
    isTrashed: Boolean = false,
    size: Long = 1_000,
    dateExpires: Long? = null,
) = MediaRow(
    id = id,
    volumeName = volumeName,
    uri = "content://media/$volumeName/images/media/$id",
    name = "IMG_$id.jpg",
    dateTaken = id * 1_000,
    dateAdded = id,
    size = size,
    width = 4_000,
    height = 3_000,
    mimeType = "image/jpeg",
    bucketId = 1,
    bucketName = "Camera",
    relativePath = "DCIM/Camera/",
    orientation = 0,
    isTrashed = isTrashed,
    dateExpires = dateExpires,
    generation = generation,
)

/** A video row: same defaults as [mediaRow], with a duration. */
fun videoRow(
    id: Long,
    generation: Long = id,
    volumeName: String = PRIMARY,
    isTrashed: Boolean = false,
    size: Long = 5_000,
    durationMs: Long = 12_000,
) = mediaRow(id, generation, volumeName, isTrashed, size).copy(
    uri = "content://media/$volumeName/video/media/$id",
    name = "VID_$id.mp4",
    mimeType = "video/mp4",
    mediaType = MediaType.Video,
    durationMs = durationMs,
)
