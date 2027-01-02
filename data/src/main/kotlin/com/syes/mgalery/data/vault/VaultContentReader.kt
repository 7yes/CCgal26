package com.syes.mgalery.data.vault

import com.syes.mgalery.data.db.MediaDao
import com.syes.mgalery.data.db.VaultDao
import com.syes.mgalery.data.db.VaultItemEntity
import com.syes.mgalery.data.db.toMediaType
import com.syes.mgalery.domain.model.GeoPoint
import com.syes.mgalery.domain.model.MediaDetails
import com.syes.mgalery.domain.model.MediaType
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.channels.SeekableByteChannel
import java.nio.file.NoSuchFileException
import java.security.GeneralSecurityException
import javax.inject.Inject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONException

/**
 * Gate-enforcing read access to decrypted vault content (no Tink types, nothing written to disk).
 * Every method throws [VaultLockedException] while the [VaultGate] is closed, before any key or
 * file is touched. Failures are [VaultAccessException]s, or `VaultKeyException` when the key
 * material is missing.
 */
interface VaultContentReader {
    /** Decrypted JPEG bytes of the item's thumbnail, or null when it has none. */
    suspend fun thumbnail(vaultId: Long): ByteArray?

    /** Seekable decrypting channel over the item file; the CALLER closes it. `size()` is the plain size. */
    suspend fun openItem(vaultId: Long): SeekableByteChannel

    /** The decrypted metadata mapped to [MediaDetails] (the content hash never leaves `:data`); null for an unknown id. */
    suspend fun details(vaultId: Long): MediaDetails?
}

/**
 * The UNGATED core: resolves an item, checks the keys and decrypts. It does not know about
 * [VaultGate]. [RoomVaultContentReader] wraps it for every normal consumer (Coil, Media3, Details).
 * Phase E's share provider will use this core directly, authorized by a short-lived share token
 * instead of the gate, so a grant keeps working after the gate closes.
 *
 * Reads happen on `Dispatchers.IO`, nothing is written to disk, and messages carry only the
 * numeric id.
 */
internal class VaultContentSource @Inject constructor(
    private val dao: VaultDao,
    private val mediaDao: MediaDao,
    private val storage: VaultStorage,
    private val cipher: VaultCipher,
    private val keys: VaultKeyProvider,
) {
    /** Null when the item has no thumbnail; [VaultItemMissingException] for an unknown id. */
    suspend fun thumbnail(vaultId: Long): ByteArray? = io(vaultId) {
        val name = item(vaultId).thumbName ?: return@io null
        val encrypted = storage.thumbFile(name).readBytes()
        cipher.decryptBytes(encrypted, vaultId, VaultCipher.Purpose.THUMBNAIL)
    }

    /** Test seam: wraps every channel right after it is opened (identity in production). */
    internal var channelDecorator: (SeekableByteChannel) -> SeekableByteChannel = { it }

    /** Owns every open, so a cancelled caller can never drop a channel between create and deliver. */
    private val opener = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * The open runs in its own job: a caller cancelled (a swiped-away Coil request, an interrupted
     * player thread) at any moment after the channel exists gets nothing, and [resume] closes the
     * undelivered channel. Cancelling the caller does not interrupt the open itself (a header read).
     */
    suspend fun openItem(vaultId: Long): SeekableByteChannel =
        suspendCancellableCoroutine { caller ->
            opener.launch {
                try {
                    val channel = io(vaultId) {
                        val item = item(vaultId)
                        channelDecorator(
                            cipher.openChannel(
                                storage.itemFile(item.fileName),
                                vaultId,
                                VaultCipher.Purpose.ITEM,
                            ),
                        )
                    }
                    caller.resume(channel) { _, undelivered, _ -> undelivered.close() }
                } catch (e: Throwable) {
                    caller.resumeWithException(e)
                }
            }
        }

    suspend fun meta(vaultId: Long): VaultMeta = io(vaultId) { readMeta(item(vaultId)) }

    /** Null for an unknown id. */
    suspend fun details(vaultId: Long): MediaDetails? = io(vaultId) {
        keys.requireExistingKeys()
        val item = dao.item(vaultId) ?: return@io null
        val meta = readMeta(item)
        val row = mediaDao.get(vaultId)
        val type = row?.mediaType?.toMediaType()
            ?: if (meta.mimeType.startsWith("video/")) MediaType.Video else MediaType.Image
        val lat = meta.latitude
        val lon = meta.longitude
        MediaDetails(
            name = meta.name,
            relativePath = meta.relativePath,
            size = meta.plainSize,
            width = meta.width ?: row?.width ?: 0,
            height = meta.height ?: row?.height ?: 0,
            mimeType = meta.mimeType,
            takenAt = meta.takenAt ?: row?.sortKey ?: 0L,
            make = meta.make,
            model = meta.model,
            iso = meta.iso,
            aperture = meta.aperture,
            exposureSeconds = meta.exposureSeconds,
            focalLengthMm = meta.focalLengthMm,
            location = if (lat != null && lon != null) GeoPoint(lat, lon) else null,
            type = type,
            durationMs = meta.durationMs,
            videoCodec = meta.videoCodec,
            frameRate = meta.frameRate,
            bitrate = meta.bitrate,
        )
    }

    private fun readMeta(item: VaultItemEntity): VaultMeta = try {
        VaultMeta.fromJsonBytes(
            cipher.decryptBytes(item.metaBlob, item.mediaId, VaultCipher.Purpose.META),
        )
    } catch (e: GeneralSecurityException) {
        throw VaultCorruptException(item.mediaId, e)
    } catch (e: JSONException) {
        throw VaultCorruptException(item.mediaId, e)
    }

    /** Keys first (never creates any), then the row; ENCRYPTED, SECURED and RESTORING all hold files. */
    private suspend fun item(vaultId: Long): VaultItemEntity {
        keys.requireExistingKeys()
        return dao.item(vaultId) ?: throw VaultItemMissingException(vaultId)
    }

    /** Runs [block] on IO and maps storage and crypto failures to [VaultAccessException]s. */
    private suspend fun <T> io(vaultId: Long, block: suspend () -> T): T =
        withContext(Dispatchers.IO) {
            try {
                block()
            } catch (e: VaultAccessException) {
                throw e
            } catch (e: FileNotFoundException) {
                throw VaultItemMissingException(vaultId, e)
            } catch (e: NoSuchFileException) {
                throw VaultItemMissingException(vaultId, e)
            } catch (e: GeneralSecurityException) {
                throw VaultCorruptException(vaultId, e)
            } catch (e: IOException) {
                throw VaultCorruptException(vaultId, e)
            }
        }
}

class RoomVaultContentReader @Inject internal constructor(
    private val source: VaultContentSource,
    private val gate: VaultGate,
) : VaultContentReader {
    override suspend fun thumbnail(vaultId: Long): ByteArray? {
        checkOpen()
        return source.thumbnail(vaultId)
    }

    override suspend fun openItem(vaultId: Long): SeekableByteChannel {
        checkOpen()
        return source.openItem(vaultId)
    }

    override suspend fun details(vaultId: Long): MediaDetails? {
        checkOpen()
        return source.details(vaultId)
    }

    private fun checkOpen() {
        if (!gate.isOpen()) throw VaultLockedException()
    }
}
