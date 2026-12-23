package com.syes.mgalery.data.sync

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.database.Cursor
import android.os.Bundle
import android.provider.MediaStore
import com.syes.mgalery.domain.model.MediaType
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

/**
 * Reads pictures and videos through the Files collection (one query for both), but builds each
 * row's URI from its typed collection (`Images.Media` / `Video.Media`): consent requests and Coil
 * need those.
 *
 * Every column read here exists on the Files table for media rows. For videos, ORIENTATION may be
 * null (read as 0) and WIDTH/HEIGHT are reported as MediaStore stores them (unrotated).
 */
class AndroidMediaStoreSource @Inject constructor(
    @ApplicationContext private val context: Context,
) : MediaStoreSource {

    private val resolver: ContentResolver get() = context.contentResolver

    override fun volumes(): Map<String, String> =
        MediaStore.getExternalVolumeNames(context).associateWith {
            MediaStore.getVersion(context, it)
        }

    override fun generation(volume: String): Long = MediaStore.getGeneration(context, volume)

    override suspend fun scan(
        volume: String,
        sinceGeneration: Long?,
        onBatch: suspend (List<MediaRow>) -> Unit,
    ) {
        if (sinceGeneration == null) {
            queryInBatches(volume, null, null, onBatch)
        } else {
            queryInBatches(
                volume,
                "${MediaStore.MediaColumns.GENERATION_MODIFIED} > ?",
                arrayOf(sinceGeneration.toString()),
                onBatch,
            )
        }
    }

    override suspend fun scanIds(
        volume: String,
        ids: Collection<Long>,
        onBatch: suspend (List<MediaRow>) -> Unit,
    ) {
        for (chunk in ids.chunked(ID_CHUNK)) {
            val placeholders = chunk.joinToString(",") { "?" }
            queryInBatches(
                volume,
                "${MediaStore.MediaColumns._ID} IN ($placeholders)",
                Array(chunk.size) { chunk[it].toString() },
                onBatch,
            )
        }
    }

    private suspend fun queryInBatches(
        volume: String,
        selection: String?,
        selectionArgs: Array<String>?,
        onBatch: suspend (List<MediaRow>) -> Unit,
    ) {
        val args = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, mediaSelection(selection))
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, selectionArgs)
        }
        val cursor =
            resolver.query(MediaStore.Files.getContentUri(volume), PROJECTION, args, null)
                ?: error("MediaStore query failed for $volume")
        cursor.use {
            val columns = Columns(it)
            val batch = ArrayList<MediaRow>(BATCH_SIZE)
            while (it.moveToNext()) {
                batch += columns.read(it, volume)
                if (batch.size == BATCH_SIZE) {
                    onBatch(batch.toList())
                    batch.clear()
                }
            }
            if (batch.isNotEmpty()) onBatch(batch.toList())
        }
    }

    override fun ids(volume: String): Set<Long> {
        val args = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, mediaSelection(null))
        }
        // Never treat "no cursor" as "no media": that would delete the whole index.
        val cursor = resolver.query(
            MediaStore.Files.getContentUri(volume),
            arrayOf(MediaStore.MediaColumns._ID),
            args,
            null,
        ) ?: error("MediaStore ID query failed for $volume")
        return cursor.use { buildSet { while (it.moveToNext()) add(it.getLong(0)) } }
    }

    override fun changes(): Flow<Unit> = callbackFlow {
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        resolver.registerContentObserver(
            MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
            true,
            observer,
        )
        awaitClose { resolver.unregisterContentObserver(observer) }
    }.conflate()

    private class Columns(cursor: Cursor) {
        private val mediaType = cursor.getColumnIndexOrThrow(
            MediaStore.Files.FileColumns.MEDIA_TYPE,
        )
        private val duration = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DURATION)
        private val id = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
        private val name = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
        private val dateTaken = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_TAKEN)
        private val dateAdded = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
        private val size = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
        private val width = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.WIDTH)
        private val height = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.HEIGHT)
        private val mimeType = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
        private val bucketId = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.BUCKET_ID)
        private val bucketName = cursor.getColumnIndexOrThrow(
            MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
        )
        private val relativePath = cursor.getColumnIndexOrThrow(
            MediaStore.MediaColumns.RELATIVE_PATH,
        )
        private val orientation = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.ORIENTATION)
        private val isTrashed = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.IS_TRASHED)
        private val dateExpires = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_EXPIRES)
        private val generation = cursor.getColumnIndexOrThrow(
            MediaStore.MediaColumns.GENERATION_MODIFIED,
        )

        fun read(cursor: Cursor, volume: String): MediaRow {
            val rowId = cursor.getLong(id)
            val isVideo = cursor.getInt(mediaType) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
            val collection = if (isVideo) {
                MediaStore.Video.Media.getContentUri(volume)
            } else {
                MediaStore.Images.Media.getContentUri(volume)
            }
            return MediaRow(
                id = rowId,
                volumeName = volume,
                uri = ContentUris.withAppendedId(collection, rowId).toString(),
                name = cursor.getString(name).orEmpty(),
                dateTaken = cursor.longOrNull(dateTaken)?.takeIf { it > 0 },
                dateAdded = cursor.getLong(dateAdded),
                size = cursor.getLong(size),
                width = cursor.getInt(width),
                height = cursor.getInt(height),
                mimeType = cursor.getString(mimeType).orEmpty(),
                bucketId = cursor.getLong(bucketId),
                bucketName = cursor.getString(bucketName).orEmpty(),
                relativePath = cursor.getString(relativePath),
                orientation = cursor.getInt(orientation),
                isTrashed = cursor.getInt(isTrashed) == 1,
                dateExpires = cursor.longOrNull(dateExpires),
                generation = cursor.getLong(generation),
                mediaType = if (isVideo) MediaType.Video else MediaType.Image,
                durationMs = if (isVideo) cursor.longOrNull(duration)?.takeIf { it > 0 } else null,
            )
        }

        private fun Cursor.longOrNull(index: Int): Long? =
            if (isNull(index)) null else getLong(index)
    }

    private companion object {
        const val BATCH_SIZE = 500
        const val ID_CHUNK = 500
        val PROJECTION = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.DATE_TAKEN,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.WIDTH,
            MediaStore.MediaColumns.HEIGHT,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.BUCKET_ID,
            MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.ORIENTATION,
            MediaStore.MediaColumns.IS_TRASHED,
            MediaStore.MediaColumns.DATE_EXPIRES,
            MediaStore.MediaColumns.GENERATION_MODIFIED,
            MediaStore.Files.FileColumns.MEDIA_TYPE,
            MediaStore.MediaColumns.DURATION,
        )

        /** Pictures and videos only: the Files collection also holds audio, documents, etc. */
        const val MEDIA_TYPE_FILTER =
            "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN " +
                "(${MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE}, " +
                "${MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO})"

        fun mediaSelection(selection: String?): String =
            if (selection == null) MEDIA_TYPE_FILTER else "($selection) AND $MEDIA_TYPE_FILTER"
    }
}
