package com.syes.mgalery.core.image

import coil3.ComponentRegistry
import coil3.ImageLoader
import coil3.Uri
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.intercept.Interceptor
import coil3.request.CachePolicy
import coil3.request.ImageResult
import coil3.request.Options
import com.syes.mgalery.data.vault.VaultContentReader
import java.io.IOException
import java.nio.channels.Channels
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okio.Buffer
import okio.FileHandle
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.Path
import okio.Sink
import okio.buffer
import okio.source

/** URI scheme of encrypted vault content; see [VaultRef]. */
const val VAULT_SCHEME = "veil-vault"

/** What a `veil-vault://` URI points at. */
enum class VaultKind(val host: String) {
    /** The full (decrypted on demand) photo. */
    Item("items"),

    /** The small encrypted JPEG thumbnail of an item (photo or video). */
    Thumb("thumbs"),
}

/** A parsed `veil-vault://items|thumbs/<id>` URI. */
data class VaultRef(val kind: VaultKind, val id: Long)

private val VAULT_URI = Regex("^$VAULT_SCHEME://(items|thumbs)/(-?[0-9]{1,18})$")

/** The reference a vault URI carries, or null for anything else (other schemes, malformed ids, extra parts). */
fun parseVaultUri(uri: String): VaultRef? {
    val match = VAULT_URI.matchEntire(uri) ?: return null
    val kind = VaultKind.entries.first { it.host == match.groupValues[1] }
    return VaultRef(kind, match.groupValues[2].toLong())
}

/** Whether [uri] is a vault item or thumbnail URI. */
fun isVaultUri(uri: String): Boolean = parseVaultUri(uri) != null

/**
 * The encrypted thumbnail of a vault item URI (`veil-vault://items/<id>` becomes
 * `veil-vault://thumbs/<id>`); null for anything that is not an item URI.
 */
fun vaultThumbnailUri(uri: String): String? {
    val ref = parseVaultUri(uri)?.takeIf { it.kind == VaultKind.Item } ?: return null
    return "$VAULT_SCHEME://${VaultKind.Thumb.host}/${ref.id}"
}

/**
 * Coil fetcher for `veil-vault://` URIs. Coil maps a `String` or `android.net.Uri` to a `coil3.Uri`
 * before it asks fetchers, so this factory handles `coil3.Uri` only.
 */
class VaultImageFetcher(private val reader: VaultContentReader, private val ref: VaultRef) :
    Fetcher {

    override suspend fun fetch(): FetchResult = when (ref.kind) {
        VaultKind.Item -> streamItem()
        VaultKind.Thumb -> thumbnail()
    }

    /**
     * The decrypting channel becomes an okio source that Coil reads as it decodes (and downsamples);
     * Coil closes the source on success, failure and cancellation, which closes the channel.
     */
    private suspend fun streamItem(): FetchResult {
        val channel = reader.openItem(ref.id)
        try {
            currentCoroutineContext().ensureActive()
            val source = Channels.newInputStream(channel).source().buffer()
            return SourceFetchResult(
                source = ImageSource(source, NoWriteFileSystem),
                mimeType = null,
                dataSource = DataSource.DISK,
            )
        } catch (e: Throwable) {
            channel.close()
            throw e
        }
    }

    private suspend fun thumbnail(): FetchResult {
        val bytes = reader.thumbnail(ref.id) ?: throw VaultThumbnailUnavailableException(ref.id)
        return SourceFetchResult(
            source = ImageSource(Buffer().write(bytes), NoWriteFileSystem),
            mimeType = null,
            dataSource = DataSource.MEMORY,
        )
    }

    class Factory(private val reader: VaultContentReader) : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            if (data.scheme != VAULT_SCHEME) return null
            val ref = parseVaultUri(data.toString()) ?: return null
            return VaultImageFetcher(reader, ref)
        }
    }
}

/** The item has no thumbnail; the UI treats it like an image it cannot decode (placeholder). */
class VaultThumbnailUnavailableException(vaultId: Long) :
    IOException("Vault item $vaultId has no thumbnail")

/**
 * The file system handed to Coil's [ImageSource]. Coil only uses it to spill a source into a temp
 * file (`ImageSource.file()`, needed by decoders that cannot read a stream); that would put
 * decrypted bytes on disk, so every write fails instead.
 */
private object NoWriteFileSystem : ForwardingFileSystem(FileSystem.SYSTEM) {
    override fun sink(file: Path, mustCreate: Boolean): Sink = denied()

    override fun appendingSink(file: Path, mustExist: Boolean): Sink = denied()

    override fun openReadWrite(file: Path, mustCreate: Boolean, mustExist: Boolean): FileHandle =
        denied()

    override fun createDirectory(dir: Path, mustCreate: Boolean) = denied()

    override fun atomicMove(source: Path, target: Path) = denied()

    private fun denied(): Nothing = throw IOException("Vault content is never written to disk")
}

/** Registers the vault interceptor and fetcher; shared by the app's loader and the tests. */
fun ComponentRegistry.Builder.addVaultComponents(reader: VaultContentReader) {
    add(VaultRequestInterceptor())
    add(VaultImageFetcher.Factory(reader))
}

/** Forces `diskCachePolicy = DISABLED` on every vault request, whoever built it (Telephoto asks for WRITE_ONLY). */
class VaultRequestInterceptor : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        if (!isVaultData(request.data) || request.diskCachePolicy == CachePolicy.DISABLED) {
            return chain.proceed()
        }
        val safe = request.newBuilder().diskCachePolicy(CachePolicy.DISABLED).build()
        return chain.withRequest(safe).proceed()
    }

    /** `String`, `coil3.Uri` and `android.net.Uri` models all print as their URI. */
    private fun isVaultData(data: Any): Boolean = data.toString().startsWith("$VAULT_SCHEME://")
}
