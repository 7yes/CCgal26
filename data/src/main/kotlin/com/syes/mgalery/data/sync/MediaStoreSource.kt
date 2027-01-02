package com.syes.mgalery.data.sync

import com.syes.mgalery.data.db.MediaEntity
import com.syes.mgalery.data.db.mediaFingerprint
import com.syes.mgalery.data.db.toColumn
import com.syes.mgalery.domain.model.MediaType
import kotlinx.coroutines.flow.Flow

/** One MediaStore image or video row. */
data class MediaRow(
    val id: Long,
    val volumeName: String,
    val uri: String,
    val name: String,
    val dateTaken: Long?,
    val dateAdded: Long,
    val size: Long,
    val width: Int,
    val height: Int,
    val mimeType: String,
    val bucketId: Long,
    val bucketName: String,
    val relativePath: String?,
    val orientation: Int,
    val isTrashed: Boolean,
    val dateExpires: Long?,
    val generation: Long,
    val mediaType: MediaType = MediaType.Image,
    val durationMs: Long? = null,
)

/** Read access to MediaStore images and videos (faked in tests). Implementations block: call them off the main thread. */
interface MediaStoreSource {
    /** Mounted external volumes mapped to their MediaStore version. */
    fun volumes(): Map<String, String>

    /** Streams rows (trashed included) changed after [sinceGeneration] (null = all) in batches. Throws if MediaStore is unavailable. */
    suspend fun scan(
        volume: String,
        sinceGeneration: Long?,
        onBatch: suspend (List<MediaRow>) -> Unit,
    )

    /** The volume's current generation. Read before scanning so changes made during the scan are re-read next time. */
    fun generation(volume: String): Long

    /** Streams the rows (trashed included) with the given IDs, in batches. Throws if MediaStore is unavailable. */
    suspend fun scanIds(
        volume: String,
        ids: Collection<Long>,
        onBatch: suspend (List<MediaRow>) -> Unit,
    )

    /** Every image and video ID currently in [volume], trashed included. Throws if MediaStore is unavailable. */
    fun ids(volume: String): Set<Long>

    /** Emits when MediaStore reports an image or video change. */
    fun changes(): Flow<Unit>
}

internal fun MediaRow.toEntity() = MediaEntity(
    id = id,
    volumeName = volumeName,
    uri = uri,
    name = name,
    dateTaken = dateTaken,
    dateAdded = dateAdded,
    sortKey = dateTaken ?: (dateAdded * 1_000),
    size = size,
    width = width,
    height = height,
    mimeType = mimeType,
    bucketId = bucketId,
    bucketName = bucketName,
    relativePath = relativePath,
    orientation = orientation,
    isTrashed = isTrashed,
    dateExpires = dateExpires,
    isAvailable = true,
    fingerprint = mediaFingerprint(size, width, height),
    mediaType = mediaType.toColumn(),
    durationMs = durationMs,
)
