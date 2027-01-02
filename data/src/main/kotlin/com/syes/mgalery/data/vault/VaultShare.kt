package com.syes.mgalery.data.vault

import android.net.Uri
import java.io.FileNotFoundException
import java.nio.channels.SeekableByteChannel
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.runBlocking

/**
 * Sharing from the vault (plan §5.7). Two narrow doors, so the ungated [VaultContentSource] stays
 * private to `:data`:
 *
 * - [VaultShareGrants] is what the UI calls: it refuses while the vault gate is closed and turns
 *   items into share URIs backed by short-lived tokens.
 * - [VaultShareSource] is what the share provider calls: it answers only for a live token and
 *   does NOT look at the gate, because the Sharesheet relocks Veil while the receiving app reads.
 *
 * Nothing in here logs a name, a path or a token.
 */
interface VaultShareGrants {
    /**
     * Grants a share URI per vault id (duplicates and ordinary ids are dropped), in order. All or
     * nothing: when the gate is closed ([VaultShareResult.Locked]) or any item cannot be read
     * ([VaultShareResult.Failed]) no grant survives.
     */
    suspend fun grant(vaultIds: List<Long>): VaultShareResult

    /** Forgets every grant of these items (they were deleted for good). */
    fun revoke(vaultIds: Collection<Long>)
}

sealed interface VaultShareResult {
    /** [items] has one entry per distinct vault id asked for, in the order of the request. */
    data class Granted(val items: List<VaultShareGrant>) : VaultShareResult

    /** The gate was closed: nothing was read and nothing granted. */
    data object Locked : VaultShareResult

    /** An item was missing, corrupt or its key unavailable: nothing was granted. */
    data object Failed : VaultShareResult
}

/** A share URI for one vault item plus the real MIME type from its encrypted metadata. */
class VaultShareGrant(val vaultId: Long, val uri: String, val mimeType: String) {
    // The uri carries the real file name.
    override fun toString(): String = "VaultShareGrant(<redacted>)"
}

/** What a live token stands for, as the provider answers `query` and `getType`. */
class VaultShareInfo(val name: String, val mimeType: String, val size: Long) {
    override fun toString(): String = "VaultShareInfo(<redacted>)"
}

/**
 * The provider's only way to vault content: a token that was granted and has not expired. Every
 * failure (unknown, malformed, expired, item gone, corrupt, no keys) is the same
 * [FileNotFoundException], so a caller cannot probe which tokens exist.
 */
interface VaultShareSource {
    @Throws(FileNotFoundException::class)
    fun info(token: String): VaultShareInfo

    /** A seekable decrypting channel; the CALLER closes it. `size()` is the plain size. */
    @Throws(FileNotFoundException::class)
    fun open(token: String): SeekableByteChannel
}

/** URIs of the share provider: `content://<authority>/<token>/<display name>`. */
object VaultShareUris {
    const val AUTHORITY = "com.syes.mgalery.vaultshare"

    fun build(token: String, name: String, authority: String = AUTHORITY): String = Uri.Builder()
        .scheme("content")
        .authority(authority)
        .appendPath(token)
        .appendPath(name)
        .build()
        .toString()

    /** The token of a share [uri] (exactly two path segments), or null for any other shape. */
    fun tokenOf(uri: Uri): String? {
        val segments = uri.pathSegments
        return if (segments.size == 2) segments[0] else null
    }
}

internal fun notFound(): FileNotFoundException = FileNotFoundException("No such share")

/**
 * Concurrent open channels are bounded ([maxPerToken] for one token, [maxOpen] overall): a receiver
 * that opens a URI in a loop without closing it gets the same not found instead of exhausting file
 * descriptors and memory. The count goes up when a channel is opened and down when it is closed (the
 * descriptor's `onRelease`), also when the open itself fails.
 */
class TokenGatedVaultShareSource internal constructor(
    private val store: ShareGrantStore,
    private val source: VaultContentSource,
    private val maxPerToken: Int,
    private val maxOpen: Int,
) : VaultShareSource {
    @Inject
    internal constructor(store: ShareGrantStore, source: VaultContentSource) :
        this(store, source, MAX_PER_TOKEN, MAX_OPEN)

    private val lock = Any()
    private val perToken = HashMap<String, Int>()
    private var openCount = 0

    override fun info(token: String): VaultShareInfo {
        val grant = store.lookup(token) ?: throw notFound()
        return VaultShareInfo(grant.name, grant.mimeType, grant.size)
    }

    override fun open(token: String): SeekableByteChannel {
        val grant = store.lookup(token) ?: throw notFound()
        reserve(token)
        val channel = try {
            // The provider call is synchronous on a binder thread; the open itself runs on IO.
            runBlocking { source.openItem(grant.itemId) }
        } catch (e: CancellationException) {
            release(token)
            throw e
        } catch (_: Exception) {
            release(token)
            throw notFound()
        }
        return CountedChannel(channel) { release(token) }
    }

    private fun reserve(token: String) = synchronized(lock) {
        val mine = perToken[token] ?: 0
        if (mine >= maxPerToken || openCount >= maxOpen) throw notFound()
        perToken[token] = mine + 1
        openCount++
    }

    private fun release(token: String) = synchronized(lock) {
        openCount--
        val left = (perToken[token] ?: 1) - 1
        if (left <= 0) perToken.remove(token) else perToken[token] = left
    }

    internal val openChannels: Int get() = synchronized(lock) { openCount }

    private companion object {
        const val MAX_PER_TOKEN = 8
        const val MAX_OPEN = 64
    }
}

/** Runs [onClosed] exactly once, however often (or from whichever thread) the channel is closed. */
private class CountedChannel(
    private val delegate: SeekableByteChannel,
    private val onClosed: () -> Unit,
) : SeekableByteChannel by delegate {
    private val closed = java.util.concurrent.atomic.AtomicBoolean(false)

    override fun close() {
        try {
            delegate.close()
        } finally {
            if (closed.compareAndSet(false, true)) onClosed()
        }
    }
}

class RoomVaultShareGrants @Inject internal constructor(
    private val gate: VaultGate,
    private val source: VaultContentSource,
    private val store: ShareGrantStore,
) : VaultShareGrants {
    override suspend fun grant(vaultIds: List<Long>): VaultShareResult {
        val ids = vaultIds.filter { it < 0 }.distinct()
        if (ids.isEmpty()) return VaultShareResult.Granted(emptyList())
        if (!gate.isOpen()) return VaultShareResult.Locked
        val issued = ArrayList<String>(ids.size)
        try {
            val items = ids.map { id ->
                // Re-checked per item: the gate may close while the metadata is being read.
                if (!gate.isOpen()) {
                    store.revokeTokens(issued)
                    return VaultShareResult.Locked
                }
                val meta = source.meta(id)
                val name = sanitizeShareName(meta.name)
                val mime = meta.mimeType.ifBlank { FALLBACK_MIME }
                val token = store.issue(id, name, mime, meta.plainSize)
                issued += token
                VaultShareGrant(id, VaultShareUris.build(token, name), mime)
            }
            return VaultShareResult.Granted(items)
        } catch (e: CancellationException) {
            store.revokeTokens(issued)
            throw e
        } catch (_: Exception) {
            store.revokeTokens(issued)
            return VaultShareResult.Failed
        }
    }

    override fun revoke(vaultIds: Collection<Long>) = store.revoke(vaultIds)

    private companion object {
        const val FALLBACK_MIME = "application/octet-stream"
    }
}
