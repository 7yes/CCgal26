package com.syes.mgalery.data.sync

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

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
        val collection = MediaStore.Images.Media.getContentUri(volume)
        val args = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
            if (selection != null) {
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, selectionArgs)
            }
        }
        val cursor =
            resolver.query(collection, PROJECTION, args, null)
                ?: error("MediaStore query failed for $volume")
        cursor.use {
            val columns = Columns(it)
            val batch = ArrayList<MediaRow>(BATCH_SIZE)
            while (it.moveToNext()) {
                batch += columns.read(it, volume, collection)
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
        }
        // Never treat "no cursor" as "no photos": that would delete the whole index.
        val cursor = resolver.query(
            MediaStore.Images.Media.getContentUri(volume),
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
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
            true,
            observer,
        )
        awaitClose { resolver.unregisterContentObserver(observer) }
    }.conflate()

    private class Columns(cursor: Cursor) {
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

        fun read(cursor: Cursor, volume: String, collection: Uri): MediaRow {
            val rowId = cursor.getLong(id)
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
        )
    }
}
