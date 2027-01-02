package com.syes.mgalery.domain.model

enum class MediaType { Image, Video }

/**
 * A picture or video from the local index. [takenAt] is epoch millis (date taken, else date added) and is
 * the timeline order. [width]/[height] are as displayed (EXIF rotation applied).
 */
data class MediaItem(
    val id: Long,
    val uri: String,
    val name: String,
    val takenAt: Long,
    val size: Long,
    val width: Int,
    val height: Int,
    val mimeType: String,
    val bucketId: Long,
    val bucketName: String,
    val isFavorite: Boolean,
    /** Carries at least one private tag (the 🔒 badge; spec §3.4). */
    val hasPrivateTags: Boolean = false,
    val type: MediaType = MediaType.Image,
    /** Playback length in millis; null for pictures and for videos whose length is unknown. */
    val durationMs: Long? = null,
    /**
     * Stored encrypted in app storage, not in MediaStore; [uri] uses the `veil-vault://` scheme and
     * [id] is negative.
     */
    val isVault: Boolean = false,
)

/** What the Sharesheet needs of one visible item: its content URI and the MIME type of its index row. */
data class ShareItem(val uri: String, val mimeType: String)

/** Narrows any [MediaFilter] by media type; [All] keeps pictures and videos together. */
enum class MediaTypeFilter {
    All,
    Photos,
    Videos,
    ;

    fun matches(type: MediaType): Boolean = when (this) {
        All -> true
        Photos -> type == MediaType.Image
        Videos -> type == MediaType.Video
    }
}

/** Which pictures a grid or the viewer shows. */
sealed interface MediaFilter {
    data object All : MediaFilter
    data object Favorites : MediaFilter
    data class Folder(val bucketId: Long) : MediaFilter

    /** Tag search (spec §3.3): pictures carrying every tag in [tagIds]. */
    data class Tagged(val tagIds: Set<Long>) : MediaFilter

    /**
     * Veil Keys' Browse private (spec §3.5), inclusive: every picture with a private tag ([tagId]
     * null) or with [tagId]. Never follows the strict rule.
     */
    data class Private(val tagId: Long?) : MediaFilter
}

/** An album tile. [name] is null for the built-in collections (the UI labels them). */
data class Album(val filter: MediaFilter, val name: String?, val coverUri: String?, val count: Int)

data class Albums(val all: Album, val favorites: Album, val folders: List<Album>)

data class GeoPoint(val latitude: Double, val longitude: Double)

/**
 * File info plus EXIF for pictures or container metadata for videos; those fields are null when missing
 * or unreadable. [width]/[height] are as displayed (rotation applied).
 */
data class MediaDetails(
    val name: String,
    val relativePath: String?,
    val size: Long,
    val width: Int,
    val height: Int,
    val mimeType: String,
    val takenAt: Long,
    val make: String?,
    val model: String?,
    val iso: Int?,
    val aperture: Double?,
    val exposureSeconds: Double?,
    val focalLengthMm: Double?,
    val location: GeoPoint?,
    val type: MediaType = MediaType.Image,
    /** Videos only: playback length in millis. */
    val durationMs: Long? = null,
    /** Videos only: the video track's mime type (e.g. video/avc), else the container's. */
    val videoCodec: String? = null,
    /** Videos only: frames per second. */
    val frameRate: Double? = null,
    /** Videos only: average bits per second. */
    val bitrate: Long? = null,
)

/** How much of the photo library the user granted. */
enum class MediaAccess { FULL, PARTIAL, NONE }
