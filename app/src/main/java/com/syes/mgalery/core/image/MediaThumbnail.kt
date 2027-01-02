package com.syes.mgalery.core.image

import android.graphics.Bitmap
import android.os.CancellationSignal
import android.util.Size
import androidx.core.graphics.scale
import androidx.core.net.toUri
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.key.Keyer
import coil3.request.Options
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Coil model for grid cells: served from MediaStore's cached thumbnail instead of decoding the
 * original. The fetcher caps the short edge at 512 px and returns a hardware bitmap, so the output
 * is the same for any cell size and Coil reuses it everywhere.
 */
data class MediaThumbnail(val uri: String)

/** Memory-cache key of a grid thumbnail; the viewer uses it as its placeholder while the full image loads. */
fun thumbnailCacheKey(mediaId: Long): String = "thumb-$mediaId"

class MediaThumbnailFetcher(private val data: MediaThumbnail, private val options: Options) :
    Fetcher {

    override suspend fun fetch(): FetchResult {
        val box = Size(THUMBNAIL_BOX_PX, THUMBNAIL_BOX_PX)
        val signal = CancellationSignal()
        val done = AtomicBoolean(false)
        val loaded = coroutineScope {
            // Cancels the MediaStore request as soon as Coil cancels this load (e.g. the cell
            // scrolled away).
            val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    if (!done.get()) signal.cancel()
                }
            }
            try {
                options.context.contentResolver.loadThumbnail(data.uri.toUri(), box, signal)
            } finally {
                done.set(true)
                watcher.cancel()
            }
        }
        return ImageFetchResult(
            image = normalize(loaded).asImage(),
            isSampled = false,
            dataSource = DataSource.DISK,
        )
    }

    /** Caps the short edge at [MAX_SHORT_EDGE_PX], then moves the pixels to the GPU. */
    private fun normalize(source: Bitmap): Bitmap {
        var bitmap = source
        val shortEdge = min(bitmap.width, bitmap.height)
        if (shortEdge > MAX_SHORT_EDGE_PX) {
            val scale = MAX_SHORT_EDGE_PX.toFloat() / shortEdge
            val width = max(1, (bitmap.width * scale).roundToInt())
            val height = max(1, (bitmap.height * scale).roundToInt())
            val scaled = bitmap.scale(width, height)
            if (scaled !== bitmap) {
                bitmap.recycle()
                bitmap = scaled
            }
        }
        val hardware = bitmap.copy(Bitmap.Config.HARDWARE, false)
        if (hardware != null) {
            bitmap.recycle()
            bitmap = hardware
        }
        return bitmap
    }

    class Factory : Fetcher.Factory<MediaThumbnail> {
        override fun create(
            data: MediaThumbnail,
            options: Options,
            imageLoader: ImageLoader,
        ): Fetcher = MediaThumbnailFetcher(data, options)
    }

    private companion object {
        /** Larger than MediaStore's cached thumbnails, so none is subsampled client-side. */
        const val THUMBNAIL_BOX_PX = 1024
        const val MAX_SHORT_EDGE_PX = 512
    }
}

class MediaThumbnailKeyer : Keyer<MediaThumbnail> {
    override fun key(data: MediaThumbnail, options: Options): String = "thumb:${data.uri}"
}
