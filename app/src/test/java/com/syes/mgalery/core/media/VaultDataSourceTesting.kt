package com.syes.mgalery.core.media

import com.syes.mgalery.data.vault.VaultContentReader
import com.syes.mgalery.data.vault.VaultItemMissingException
import com.syes.mgalery.data.vault.VaultLockedException
import com.syes.mgalery.domain.model.MediaDetails
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.util.concurrent.atomic.AtomicInteger

/** A read-only channel over [bytes] that records its position changes, read sizes and closes. */
class SpyChannel(
    private val bytes: ByteArray,
    private val failReadsWith: IOException? = null,
    private val maxChunk: Int = Int.MAX_VALUE,
    /** What `size()` claims; more than the bytes = a truncated file whose reads end early. */
    private val reportedSize: Long = bytes.size.toLong(),
) : SeekableByteChannel {
    private var position = 0L
    val positionCalls = mutableListOf<Long>()
    val readSizes = mutableListOf<Int>()
    var closeCalls = 0
        private set

    override fun read(dst: ByteBuffer): Int {
        check(closeCalls == 0) { "read after close" }
        failReadsWith?.let { throw it }
        readSizes += dst.remaining()
        if (position >= bytes.size) return -1
        val count = minOf(
            dst.remaining().toLong(),
            bytes.size - position,
            maxChunk.toLong(),
        ).toInt()
        dst.put(bytes, position.toInt(), count)
        position += count
        return count
    }

    override fun write(src: ByteBuffer): Int = throw UnsupportedOperationException()

    override fun position(): Long = position

    override fun position(newPosition: Long): SeekableByteChannel = apply {
        check(closeCalls == 0) { "position after close" }
        positionCalls += newPosition
        position = newPosition
    }

    override fun size(): Long = reportedSize

    override fun truncate(size: Long): SeekableByteChannel = throw UnsupportedOperationException()

    override fun isOpen(): Boolean = closeCalls == 0

    override fun close() {
        closeCalls++
    }
}

/** A [VaultContentReader] whose items are byte arrays; every opened channel is kept for inspection. */
class SpyReader : VaultContentReader {
    @Volatile
    var open = true
    val items = mutableMapOf<Long, ByteArray>()
    val channels = mutableListOf<SpyChannel>()
    val openCalls = AtomicInteger()

    /** Thrown by `openItem` after the gate check (a corrupt header, a missing file). */
    var openFailure: Exception? = null

    /** Channels opened from now on fail every read with this. */
    var readFailure: IOException? = null

    /** Channels opened from now on return at most this many bytes per read (short reads). */
    var maxChunk = Int.MAX_VALUE

    /** Channels opened from now on claim this size while holding fewer bytes (a truncated file). */
    var reportedSize: Long? = null

    override suspend fun thumbnail(vaultId: Long): ByteArray? = null

    /** Every `openItem` call, including the ones the closed gate refused. */
    val attempts = AtomicInteger()
    val requestedIds = java.util.concurrent.CopyOnWriteArrayList<Long>()

    override suspend fun openItem(vaultId: Long): SeekableByteChannel {
        requestedIds += vaultId
        attempts.incrementAndGet()
        if (!open) throw VaultLockedException()
        openCalls.incrementAndGet()
        openFailure?.let { throw it }
        val bytes = items[vaultId] ?: throw VaultItemMissingException(vaultId)
        return SpyChannel(bytes, readFailure, maxChunk, reportedSize ?: bytes.size.toLong()).also {
            synchronized(channels) { channels += it }
        }
    }

    override suspend fun details(vaultId: Long): MediaDetails? = null
}
