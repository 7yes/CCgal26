package com.syes.mgalery.core.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.ExifInterface
import coil3.ImageLoader
import coil3.intercept.Interceptor
import coil3.memory.MemoryCache
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.ImageResult
import coil3.request.allowHardware
import coil3.size.Size
import com.syes.mgalery.data.vault.VaultContentReader
import com.syes.mgalery.data.vault.VaultItemMissingException
import com.syes.mgalery.data.vault.VaultLockedException
import com.syes.mgalery.domain.model.MediaDetails
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** A read-only channel over [bytes] that counts its reads and closes (optionally blocking its first read). */
class TrackingChannel(
    private val bytes: ByteArray,
    private val blockFirstRead: CountDownLatch? = null,
    private val readStarted: CountDownLatch? = null,
    private val failure: java.io.IOException? = null,
) : SeekableByteChannel {
    private var position = 0L
    var closed = false
        private set
    var reads = 0
        private set
    var maxRequest = 0
        private set

    override fun read(dst: ByteBuffer): Int {
        check(!closed) { "read after close" }
        reads++
        failure?.let { throw it }
        maxRequest = maxOf(maxRequest, dst.remaining())
        if (reads == 1 && blockFirstRead != null) {
            readStarted?.countDown()
            // Bounded, so a runner that never interrupts cannot hang the suite.
            blockFirstRead.await(BLOCK_SECONDS, TimeUnit.SECONDS)
        }
        if (position >= bytes.size) return -1
        val count = minOf(dst.remaining().toLong(), bytes.size - position).toInt()
        dst.put(bytes, position.toInt(), count)
        position += count
        return count
    }

    override fun write(src: ByteBuffer): Int = throw UnsupportedOperationException()

    override fun position(): Long = position

    override fun position(newPosition: Long): SeekableByteChannel = apply { position = newPosition }

    override fun size(): Long = bytes.size.toLong()

    override fun truncate(size: Long): SeekableByteChannel = throw UnsupportedOperationException()

    override fun isOpen(): Boolean = !closed

    override fun close() {
        closed = true
    }

    private companion object {
        const val BLOCK_SECONDS = 10L
    }
}

/** In-memory [VaultContentReader]: a closed gate throws like the real one. */
class FakeVaultReader : VaultContentReader {
    @Volatile
    var open = true
    val items = mutableMapOf<Long, ByteArray>()

    /** A key with a null value is an item without a thumbnail. */
    val thumbs = mutableMapOf<Long, ByteArray?>()
    val channels = mutableListOf<TrackingChannel>()
    val openItemCalls = AtomicInteger()
    val thumbnailCalls = AtomicInteger()
    var blockFirstRead: CountDownLatch? = null
    var readStarted: CountDownLatch? = null

    /** Every read of a channel opened from now on fails (a ciphertext that does not authenticate). */
    var readFailure: java.io.IOException? = null

    override suspend fun thumbnail(vaultId: Long): ByteArray? {
        if (!open) throw VaultLockedException()
        thumbnailCalls.incrementAndGet()
        if (vaultId !in thumbs) throw VaultItemMissingException(vaultId)
        return thumbs.getValue(vaultId)
    }

    override suspend fun openItem(vaultId: Long): SeekableByteChannel {
        if (!open) throw VaultLockedException()
        openItemCalls.incrementAndGet()
        val bytes = items[vaultId] ?: throw VaultItemMissingException(vaultId)
        return TrackingChannel(bytes, blockFirstRead, readStarted, readFailure).also {
            synchronized(channels) { channels += it }
        }
    }

    override suspend fun details(vaultId: Long): MediaDetails? = null
}

/** Records the request data of every request and answers with an error, so no fetcher runs. */
class RecordingInterceptor : Interceptor {
    val requests = mutableListOf<ImageRequest>()

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        synchronized(requests) { requests += chain.request }
        return ErrorResult(null, chain.request, RuntimeException("recorded"))
    }
}

/** Sits behind the vault interceptor and keeps the request the fetcher would have seen. */
class SpyInterceptor : Interceptor {
    @Volatile
    var seen: ImageRequest? = null

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        seen = chain.request
        return chain.proceed()
    }
}

fun vaultLoader(
    context: Context,
    reader: VaultContentReader,
    configure: coil3.ComponentRegistry.Builder.() -> Unit = {},
): ImageLoader = ImageLoader.Builder(context)
    .components {
        addVaultComponents(reader)
        configure()
    }
    .memoryCache { MemoryCache.Builder().maxSizeBytes(CACHE_BYTES).build() }
    .diskCache(null)
    .build()

fun vaultRequest(context: Context, data: Any, key: String? = null): ImageRequest =
    ImageRequest.Builder(context)
        .data(data)
        .memoryCacheKey(key)
        .size(Size.ORIGINAL)
        .allowHardware(false)
        .build()

private const val CACHE_BYTES = 16L * 1024 * 1024
private const val SEED = 42L
private const val ALPHA = 0xFF000000.toInt()

/** A solid-color JPEG (or PNG) of the given size, optionally carrying [marker] in a JPEG comment segment. */
fun imageBytes(
    width: Int,
    height: Int,
    png: Boolean = false,
    marker: ByteArray? = null,
): ByteArray {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    bitmap.eraseColor(Color.rgb(200, 30, 60))
    if (png) {
        // Noise does not compress: the file is big enough to be read in many chunks.
        val random = java.util.Random(SEED)
        bitmap.setPixels(
            IntArray(width * height) {
                random.nextInt() or ALPHA
            },
            0,
            width,
            0,
            0,
            width,
            height,
        )
    }
    val out = ByteArrayOutputStream()
    bitmap.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 90, out)
    val bytes = out.toByteArray()
    if (marker == null || png) return bytes
    // SOI, then a COM segment (FF FE, length incl. its own 2 bytes), then the rest.
    val length = marker.size + 2
    return bytes.copyOfRange(0, 2) +
        byteArrayOf(0xFF.toByte(), 0xFE.toByte(), (length shr 8).toByte(), length.toByte()) +
        marker + bytes.copyOfRange(2, bytes.size)
}

/** A JPEG whose EXIF orientation tag is [orientation] (the pixels are not rotated). */
fun jpegWithOrientation(width: Int, height: Int, orientation: Int, dir: File): ByteArray {
    val file = File.createTempFile("exif", ".jpg", dir)
    file.writeBytes(imageBytes(width, height))
    ExifInterface(file.absolutePath).apply {
        setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
        saveAttributes()
    }
    return file.readBytes().also { file.delete() }
}
