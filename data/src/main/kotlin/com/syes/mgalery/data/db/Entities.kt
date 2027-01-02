package com.syes.mgalery.data.db

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** One MediaStore image or video. Owned by the sync; files are never copied. */
@Entity(
    tableName = "media",
    indices = [
        Index(value = ["isTrashed", "isAvailable", "sortKey"]),
        Index(value = ["bucketId"]),
        Index(value = ["volumeName"]),
        Index(value = ["volumeName", "fingerprint"]),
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
    /**
     * [mediaFingerprint] of the file. Tells the same picture from another one that reuses its
     * MediaStore ID after a rebuild (the sync compares it only when the ID can't be trusted).
     */
    @ColumnInfo(defaultValue = "")
    val fingerprint: String,
    /** [MEDIA_TYPE_IMAGE] or [MEDIA_TYPE_VIDEO]; rows indexed before videos are pictures. */
    @ColumnInfo(defaultValue = "1")
    val mediaType: Int = MEDIA_TYPE_IMAGE,
    /** Playback length in millis; null for pictures and for videos whose length is unknown. */
    val durationMs: Long? = null,
    /**
     * True for a vault item: negative [id], [VAULT_VOLUME], `veil-vault://items/<id>` URI. The
     * sync never scans, hides or drops these rows.
     */
    @ColumnInfo(defaultValue = "0")
    val isVault: Boolean = false,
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

data class MediaWithFavorite(
    @Embedded val media: MediaEntity,
    val isFavorite: Boolean,
    val hasPrivateTags: Boolean,
)

data class FolderRow(
    val bucketId: Long,
    val bucketName: String,
    val coverUri: String,
    val count: Int,
    val latest: Long,
)

data class CollectionRow(val count: Int, val coverUri: String?, val latest: Long?)

/** What sharing needs of one item: its content URI and the MIME type of its row. */
data class ShareRow(val uri: String, val mimeType: String)

/**
 * Pictures Veil itself moved to the bin: the only ones auto-empty may delete (spec §3.2).
 * Written after MediaStore confirms the trash, pruned once a picture leaves the bin. [dateExpires]
 * is MediaStore's expiry when Veil logged it: MediaStore sets a new one on every trash, so a
 * picture another app restored and trashed again no longer matches and is never auto-emptied.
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
data class TrashLogEntity(
    @PrimaryKey val mediaId: Long,
    val trashedAt: Long,
    val dateExpires: Long? = null,
)

data class MediaUri(val id: Long, val uri: String)

data class MediaVolume(val id: Long, val volumeName: String)

/**
 * What the sync compares to tell a reused MediaStore ID from the same picture. [isAvailable]: a row
 * hidden outside a partial grant missed the last check.
 */
data class MediaIdentity(
    val id: Long,
    val volumeName: String,
    val fingerprint: String,
    val isAvailable: Boolean,
)

/**
 * A picture's identity beyond its MediaStore `_ID`: the file's byte size and pixel size. They
 * survive renames, moves, the trash and a MediaStore rebuild (MediaStore re-reads them from the
 * file), and two different photos almost never share all three. [FINGERPRINT_SQL] must build the
 * same text.
 */
internal fun mediaFingerprint(size: Long, width: Int, height: Int): String =
    "$size:${width}x$height"

/** SQL twin of [mediaFingerprint] over the `media` columns (used by the v3 migration). */
internal const val FINGERPRINT_SQL = "size || ':' || width || 'x' || height"

/** A user tag (spec §5.2). [name] is unique ignoring (ASCII) case through its NOCASE index. */
@Entity(tableName = "tags", indices = [Index(value = ["name"], unique = true)])
data class TagEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(collate = ColumnInfo.NOCASE) val name: String,
    val isPrivate: Boolean,
    val isBuiltIn: Boolean = false,
)

/** A tag on a picture; removed with either side (cascade). */
@Entity(
    tableName = "media_tags",
    primaryKeys = ["mediaId", "tagId"],
    foreignKeys = [
        ForeignKey(
            entity = MediaEntity::class,
            parentColumns = ["id"],
            childColumns = ["mediaId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = TagEntity::class,
            parentColumns = ["id"],
            childColumns = ["tagId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["tagId"])],
)
data class MediaTagEntity(val mediaId: Long, val tagId: Long)

data class TagCountRow(@Embedded val tag: TagEntity, val count: Int)

data class TagUsageRow(val tagId: Long, val count: Int)

/**
 * Tags of a row the sync dropped, kept until the picture comes back under another MediaStore ID
 * (a rebuild, a late re-index, a move), so a private photo never loses its private tag.
 * **Private** tags are carried on every drop, matched by fingerprint alone (on any volume) and
 * kept until the tag itself is deleted (cascade) or removed by hand from a picture with that
 * fingerprint. Regular tags are carried only while verifying,
 * matched on their volume, and forgotten once it completes a verifying sync with full access.
 */
@Entity(
    tableName = "carried_tags",
    primaryKeys = ["volumeName", "fingerprint", "tagId"],
    foreignKeys = [
        ForeignKey(
            entity = TagEntity::class,
            parentColumns = ["id"],
            childColumns = ["tagId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    // fingerprint: private tags are matched by fingerprint alone.
    indices = [Index(value = ["tagId"]), Index(value = ["fingerprint"])],
)
data class CarriedTagEntity(val volumeName: String, val fingerprint: String, val tagId: Long)
