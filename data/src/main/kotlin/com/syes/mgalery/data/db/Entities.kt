package com.syes.mgalery.data.db

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** One MediaStore image. Owned by the sync; files are never copied. */
@Entity(
    tableName = "media",
    indices = [
        Index(value = ["isTrashed", "isAvailable", "sortKey"]),
        Index(value = ["bucketId"]),
        Index(value = ["volumeName"]),
    ],
)
data class MediaEntity(
    /** MediaStore `_ID` (unique across external volumes). */
    @PrimaryKey val id: Long,
    val volumeName: String,
    val uri: String,
    val name: String,
    /** Epoch millis, null when the camera didn't record it. */
    val dateTaken: Long?,
    /** Epoch seconds. */
    val dateAdded: Long,
    /** `COALESCE(dateTaken, dateAdded * 1000)`: the timeline order (newest first). */
    val sortKey: Long,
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
    /** False while the file is outside a partial grant or on an unmounted volume: hidden, not deleted. */
    val isAvailable: Boolean = true,
)

/** App-local favorites; separate so the sync never overwrites them. */
@Entity(
    tableName = "favorites",
    foreignKeys = [
        ForeignKey(
            entity = MediaEntity::class,
            parentColumns = ["id"],
            childColumns = ["mediaId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class FavoriteEntity(@PrimaryKey val mediaId: Long, val addedAt: Long)

data class MediaWithFavorite(@Embedded val media: MediaEntity, val isFavorite: Boolean)

data class FolderRow(
    val bucketId: Long,
    val bucketName: String,
    val coverUri: String,
    val count: Int,
    val latest: Long,
)

data class CollectionRow(val count: Int, val coverUri: String?, val latest: Long?)

/**
 * Pictures Veil itself moved to the bin: the only ones auto-empty may delete (spec §3.2).
 * Written after MediaStore confirms the trash, pruned once a picture leaves the bin.
 */
@Entity(
    tableName = "trash_log",
    foreignKeys = [
        ForeignKey(
            entity = MediaEntity::class,
            parentColumns = ["id"],
            childColumns = ["mediaId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class TrashLogEntity(@PrimaryKey val mediaId: Long, val trashedAt: Long)

data class MediaUri(val id: Long, val uri: String)

data class MediaVolume(val id: Long, val volumeName: String)
