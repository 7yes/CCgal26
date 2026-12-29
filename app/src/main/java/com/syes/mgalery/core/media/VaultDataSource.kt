package com.syes.mgalery.core.media

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import com.syes.mgalery.core.image.VaultKind
import com.syes.mgalery.core.image.parseVaultUri
import com.syes.mgalery.data.vault.VaultContentReader
import com.syes.mgalery.data.vault.VaultCorruptException
import com.syes.mgalery.data.vault.VaultItemMissingException
import com.syes.mgalery.data.vault.VaultLockedException
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.channels.ClosedByInterruptException
import java.nio.channels.ClosedChannelException
import java.nio.channels.SeekableByteChannel
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.runBlocking

/**
 * Media3 [DataSource] over a vault item's seekable decrypting channel: nothing is written to disk
 * and there is no proxy. Every instance owns its own channel (Media3 creates several), opened in
 * [open] and closed in [close].
 *
 * Threading: Media3 calls it from a loader thread, never the main thread. The suspending reader is
 * bridged with `runBlocking`, which is fine there (the reader switches to `Dispatchers.IO` itself).
 *
 * Ranges: a position past the end is clamped to the end (zero bytes, then end of input); a length
 * larger than what is left is clamped. The length is always known (the channel reports the plain
 * size), so nothing here depends on a `Content-Length`.
 *
 * Failures are [IOException]s (`DataSourceException`) that keep the vault cause class visible
 * ([VaultLockedException], [VaultItemMissingException], [VaultCorruptException]); messages never
 * carry content.
 */
@OptIn(markerClass = [UnstableApi::class])
class VaultDataSource(private val reader: VaultContentReader) : BaseDataSource(false) {
    private var channel: SeekableByteChannel? = null
    private var uri: Uri? = null
    private var vaultId = 0L
    private var bytesRemaining = 0L
    private var transferring = false

    override fun open(dataSpec: DataSpec): Long {
        // A reused instance that was not closed gives its old channel back first.
        closeChannel()
        val ref = parseVaultUri(dataSpec.uri.toString())?.takeIf { it.kind == VaultKind.Item }
            ?: throw DataSourceException(
                "Not a vault item uri",
                null,
                PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK,
            )
        transferInitializing(dataSpec)
        vaultId = ref.id
        val opened = openChannel(ref.id)
        try {
            val size = opened.size()
            val position = dataSpec.position.coerceAtMost(size)
            opened.position(position)
            val left = size - position
            bytesRemaining = if (dataSpec.length == C.LENGTH_UNSET.toLong()) {
                left
            } else {
                dataSpec.length.coerceIn(0, left)
            }
        } catch (e: IOException) {
            closeQuietly(opened)
            throw corrupt(e)
        } catch (e: RuntimeException) {
            closeQuietly(opened)
            throw e
        }
        channel = opened
        uri = dataSpec.uri
        transferring = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val current = channel ?: throw DataSourceException(
            "Vault data source is not open",
            null,
            PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK,
        )
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val wanted = minOf(length.toLong(), bytesRemaining).toInt()
        val count = try {
            current.read(ByteBuffer.wrap(buffer, offset, wanted))
        } catch (e: InterruptedIOException) {
            // An interruption (the player is being released), not a damaged file.
            throw e
        } catch (e: ClosedByInterruptException) {
            channel = null
            closeQuietly(current)
            throw InterruptedIOException("Vault read interrupted").apply { initCause(e) }
        } catch (e: ClosedChannelException) {
            // Closed by another thread (the gate closed and the player released): not corruption.
            channel = null
            throw DataSourceException(
                "Vault channel closed",
                e,
                PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            )
        } catch (e: IOException) {
            // The channel is no longer trustworthy; give it back at once.
            channel = null
            closeQuietly(current)
            throw corrupt(e)
        }
        if (count < 0) {
            // The file is shorter than its header promised: a truncated vault file must not play
            // as a short video.
            channel = null
            closeQuietly(current)
            throw corrupt(null)
        }
        bytesRemaining -= count
        bytesTransferred(count)
        return count
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        try {
            closeChannel()
        } finally {
            uri = null
            if (transferring) {
                transferring = false
                transferEnded()
            }
        }
    }

    private fun closeChannel() {
        val current = channel ?: return
        channel = null
        current.close()
    }

    private fun openChannel(id: Long): SeekableByteChannel = try {
        runBlocking { reader.openItem(id) }
    } catch (e: VaultLockedException) {
        throw DataSourceException(
            "Vault is locked",
            e,
            PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
        )
    } catch (e: VaultItemMissingException) {
        throw DataSourceException(
            "Vault item is missing",
            e,
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
        )
    } catch (e: VaultCorruptException) {
        throw DataSourceException(
            "Vault item is corrupt",
            e,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        )
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        throw InterruptedIOException("Vault open interrupted")
    } catch (_: CancellationException) {
        throw InterruptedIOException("Vault open cancelled")
    } catch (e: IOException) {
        throw DataSourceException(
            "Vault item could not be opened",
            e,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        )
    } catch (e: Exception) {
        // For example missing key material: still an IOException for the player.
        throw DataSourceException(
            "Vault item could not be opened",
            e,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        )
    }

    /** An I/O failure from the channel is an authentication or decryption failure of a segment. */
    private fun corrupt(cause: IOException?) = DataSourceException(
        "Vault item is corrupt",
        VaultCorruptException(vaultId, cause),
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
    )

    private fun closeQuietly(target: SeekableByteChannel) {
        try {
            target.close()
        } catch (_: IOException) {
            // Already failing; the original error is the one that matters.
        }
    }

    class Factory(private val reader: VaultContentReader) : DataSource.Factory {
        override fun createDataSource(): DataSource = VaultDataSource(reader)
    }
}

/**
 * Handles file, content, asset, http and the rest itself and hands every scheme it does not know
 * (`veil-vault`) to [VaultDataSource].
 */
@OptIn(markerClass = [UnstableApi::class])
fun vaultDataSourceFactory(context: Context, reader: VaultContentReader): DataSource.Factory =
    DefaultDataSource.Factory(context, VaultDataSource.Factory(reader))

@OptIn(markerClass = [UnstableApi::class])
fun vaultMediaSourceFactory(context: Context, reader: VaultContentReader): MediaSource.Factory =
    DefaultMediaSourceFactory(vaultDataSourceFactory(context, reader))
