package com.syes.mgalery.data.vault

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.OsConstants
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import javax.inject.Inject
import javax.inject.Singleton

/** Turns a callback into a seekable, read-only file descriptor another process can read. */
fun interface ProxyFileOpener {
    @Throws(IOException::class)
    fun open(callback: ProxyFileDescriptorCallback): ParcelFileDescriptor
}

/**
 * `StorageManager.openProxyFileDescriptor`: the system answers the receiving app's `read`, `lseek`
 * and `fstat` by calling the callback. One dedicated thread serves every descriptor (the callbacks
 * block on decryption, never on the UI or a binder thread); it exists only once something is shared.
 */
@Singleton
class StorageManagerProxyOpener @Inject constructor(
    @ApplicationContext private val context: Context,
) : ProxyFileOpener {
    private val handler: Handler by lazy {
        Handler(HandlerThread("veil-share-proxy").apply { start() }.looper)
    }

    override fun open(callback: ProxyFileDescriptorCallback): ParcelFileDescriptor {
        val storage = checkNotNull(context.getSystemService(StorageManager::class.java))
        return storage.openProxyFileDescriptor(
            ParcelFileDescriptor.MODE_READ_ONLY,
            callback,
            handler,
        )
    }
}

/**
 * Serves a decrypting [SeekableByteChannel] to the file system: `onGetSize` is the plain size,
 * `onRead` fills the whole request except at the end of the file (a short read means end of file
 * to the system), `onRelease` (the receiver closed the descriptor) closes the channel. Read only:
 * the write callbacks keep their default (EBADF). Failures surface as EIO, never with a message
 * that could carry anything about the item.
 */
internal class ChannelProxyCallback(private val channel: SeekableByteChannel) :
    ProxyFileDescriptorCallback() {
    override fun onGetSize(): Long = try {
        channel.size()
    } catch (_: IOException) {
        throw ErrnoException("size", OsConstants.EIO)
    }

    override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
        if (offset < 0 || size < 0) throw ErrnoException("read", OsConstants.EINVAL)
        val wanted = minOf(size, data.size)
        return try {
            if (offset >= channel.size()) return 0
            channel.position(offset)
            val buffer = ByteBuffer.wrap(data, 0, wanted)
            while (buffer.hasRemaining()) {
                if (channel.read(buffer) < 0) break
            }
            buffer.position()
        } catch (_: IOException) {
            throw ErrnoException("read", OsConstants.EIO)
        }
    }

    override fun onRelease() {
        try {
            channel.close()
        } catch (_: IOException) {
            // Nothing left to do with a descriptor that is already gone.
        }
    }
}

/**
 * The share provider's logic without the `ContentProvider` shell, so it can be tested: resolves a
 * share URI to its token, answers `query` and `getType` from the grant and opens the item as a
 * proxy descriptor. Unknown, malformed or expired tokens are [FileNotFoundException]s (`null` for
 * `query` and `getType`), all alike.
 */
class VaultShareEndpoint @Inject constructor(
    private val source: VaultShareSource,
    private val proxies: ProxyFileOpener,
) {
    fun type(uri: Uri): String? = infoOf(uri)?.mimeType

    /** `DISPLAY_NAME` and `SIZE` of the grant; null when the URI has no live grant. */
    fun query(uri: Uri, projection: Array<String>?): Cursor? {
        val info = infoOf(uri) ?: return null
        val columns = (projection ?: DEFAULT_PROJECTION).filter { it in DEFAULT_PROJECTION }
        val cursor = MatrixCursor(columns.toTypedArray(), 1)
        cursor.addRow(
            columns.map { if (it == OpenableColumns.DISPLAY_NAME) info.name else info.size },
        )
        return cursor
    }

    /** Read only: any mode but exactly `r` is refused, before the token is even looked at. */
    @Throws(FileNotFoundException::class)
    fun open(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Read only")
        val token = VaultShareUris.tokenOf(uri) ?: throw notFound()
        val channel = source.open(token)
        return try {
            proxies.open(ChannelProxyCallback(channel))
        } catch (_: IOException) {
            closeQuietly(channel)
            throw notFound()
        } catch (e: RuntimeException) {
            closeQuietly(channel)
            throw e
        }
    }

    private fun infoOf(uri: Uri): VaultShareInfo? {
        val token = VaultShareUris.tokenOf(uri) ?: return null
        return try {
            source.info(token)
        } catch (_: FileNotFoundException) {
            null
        }
    }

    private fun closeQuietly(channel: SeekableByteChannel) {
        try {
            channel.close()
        } catch (_: IOException) {
            // Already failing; the caller gets the failure.
        }
    }

    private companion object {
        val DEFAULT_PROJECTION = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
    }
}
