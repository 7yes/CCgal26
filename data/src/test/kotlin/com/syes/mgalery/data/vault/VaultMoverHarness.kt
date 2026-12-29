package com.syes.mgalery.data.vault

import com.google.crypto.tink.Aead
import com.google.crypto.tink.StreamingAead
import com.syes.mgalery.data.db.MEDIA_TYPE_IMAGE
import com.syes.mgalery.data.db.MediaEntity
import com.syes.mgalery.data.db.VaultJobEntity
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.sync.MediaSyncer
import com.syes.mgalery.data.testing.FakeMediaStoreSource
import com.syes.mgalery.data.testing.InMemorySyncStateStore
import com.syes.mgalery.data.testing.mediaEntity
import com.syes.mgalery.domain.model.GeoPoint
import com.syes.mgalery.domain.model.MediaDetails
import com.syes.mgalery.domain.model.MediaType
import com.syes.mgalery.domain.testing.FakeMediaAccessRepository
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Random

/** [SimulatedCrash] for the move-out steps. */
class SimulatedOutCrash(val step: MoveOutStep) : Error("crash after $step")

/**
 * Thrown by a test probe. An [Error], not an Exception: the mover maps every Exception to a failed
 * attempt, but a real process death is not catchable, so a crash must escape it untouched.
 */
class SimulatedCrash(val step: MoveStep) : Error("crash after $step")

/** The real [InMemoryVaultKeyProvider] behind switches and counters. */
class SwitchableKeys(private val delegate: InMemoryVaultKeyProvider) : VaultKeyProvider {
    var failStreaming = false
    var keysExist: Boolean
        get() = delegate.keysExist
        set(value) {
            delegate.keysExist = value
        }
    var streamingCalls = 0
        private set
    var requireCalls = 0
        private set

    override fun streamingAead(): StreamingAead {
        streamingCalls++
        if (failStreaming) throw VaultKeyException("Keystore unavailable")
        return delegate.streamingAead()
    }

    override fun aead(): Aead = delegate.aead()

    override fun requireExistingKeys() {
        requireCalls++
        delegate.requireExistingKeys()
    }
}

class FakeOriginalReader : OriginalReader {
    val bytes = mutableMapOf<String, ByteArray>()
    var opens = 0
        private set

    /** Thrown by [open] (a SecurityException under a partial grant, any runtime failure). */
    var failure: Exception? = null

    /** What [canReadOriginals] answers (the location permission). */
    var canRead = true

    override fun canReadOriginals(): Boolean = canRead

    override fun open(uri: String): InputStream {
        opens++
        failure?.let { throw it }
        val data = bytes[uri] ?: throw FileNotFoundException("no such original")
        return ByteArrayInputStream(data)
    }
}

class FakeThumbnailMaker : ThumbnailMaker {
    var result: ByteArray? = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3, 4)
    var failure: RuntimeException? = null

    /** Runs when the mover asks for a thumbnail (after the copy, before the verification). */
    var onMake: (() -> Unit)? = null

    override fun make(uri: String, type: MediaType): ByteArray? {
        onMake?.invoke()
        failure?.let { throw it }
        return result
    }
}

class FakeOriginalDetails : OriginalDetails {
    var result: MediaDetails? = null
    var failure: RuntimeException? = null

    override fun read(original: MediaEntity): MediaDetails? {
        failure?.let { throw it }
        return result
    }
}

/** Everything a mover test needs: real Room, cipher and storage (temp dir), fake seams. */
class MoverHarness(root: File, val db: VeilDatabase) {
    val keys = SwitchableKeys(InMemoryVaultKeyProvider())
    val cipher = VaultCipher(keys)
    var space = Long.MAX_VALUE
    private val vaultRoot = File(root, "vault")
    val storage = VaultStorage(vaultRoot, usableSpace = { space })
    val reader = FakeOriginalReader()
    val thumbnails = FakeThumbnailMaker()
    val details = FakeOriginalDetails()
    var hook: ((MoveStep) -> Unit)? = null
    var now = 5_000L
    val dao get() = db.vaultDao()
    val mediaDao get() = db.mediaDao()

    /** MediaStore (empty: an original is gone for the sync), consent and the originals' step. */
    val source = FakeMediaStoreSource()
    val access = FakeMediaAccessRepository()
    val consents = RecordingConsentFactory()
    val syncer = MediaSyncer(source, mediaDao, InMemorySyncStateStore(), access, db.trashDao())
    val originals = VaultOriginals(dao, mediaDao, syncer, consents)

    /** The public gallery a restore writes to (rows appear in [source] once published). */
    val writer = FakeMediaStoreWriter(source)
    var externalSpace = Long.MAX_VALUE
    var outHook: ((MoveOutStep) -> Unit)? = null

    val mover = VaultMover(
        dao,
        mediaDao,
        keys,
        cipher,
        storage,
        reader,
        thumbnails,
        details,
        { step -> hook?.invoke(step) },
        writer,
        syncer,
        { externalSpace },
        { step -> outHook?.invoke(step) },
        { now },
    )

    fun crashAtOut(step: MoveOutStep) {
        outHook = { if (it == step) throw SimulatedOutCrash(it) }
    }

    /**
     * An item that went all the way into the vault and whose original is gone (SECURED), with
     * [bytes] as its content. Returns its vault id.
     */
    suspend fun givenSecured(
        originalId: Long,
        bytes: ByteArray = randomBytes(10_000, originalId),
        mediaType: Int = MEDIA_TYPE_IMAGE,
        mimeType: String = "image/jpeg",
    ): Long {
        givenOriginal(originalId, bytes, mediaType, mimeType)
        val vaultId = enqueue(originalId).vaultId
        check(mover.moveIn(originalId) is MoveInResult.Committed)
        dao.completeOriginalRemoval(originalId)
        mediaDao.get(originalId)?.let { error("original still indexed: $it") }
        return vaultId
    }

    fun crashAt(step: MoveStep) {
        hook = { if (it == step) throw SimulatedCrash(it) }
    }

    /** Indexes an original with [bytes] as its content and returns its row. */
    suspend fun givenOriginal(
        id: Long,
        bytes: ByteArray = randomBytes(10_000, id),
        mediaType: Int = MEDIA_TYPE_IMAGE,
        mimeType: String = "image/jpeg",
        durationMs: Long? = null,
    ): MediaEntity {
        val row = mediaEntity(
            id,
            size = bytes.size.toLong(),
            mediaType = mediaType,
            mimeType = mimeType,
            durationMs = durationMs,
        )
        mediaDao.upsert(listOf(row))
        reader.bytes[row.uri] = bytes
        return row
    }

    suspend fun enqueue(id: Long): VaultJobEntity {
        RoomVaultRepository(dao, storage, FakeVaultMoveScheduler(), originals)
            .enqueueMoveIn(listOf(id))
        return checkNotNull(dao.job(id))
    }

    fun names(dir: String): Set<String> = File(vaultRoot, dir).list()?.toSet() ?: emptySet()

    fun noFiles(): Boolean = names("items").isEmpty() && names("thumbs").isEmpty() &&
        names("tmp").isEmpty()

    fun plain(vaultId: Long, fileName: String): ByteArray =
        cipher.openStream(storage.itemFile(fileName), vaultId).use { it.readBytes() }

    fun sealedOf(bytes: ByteArray) = VaultCipher.Sealed(bytes.size.toLong(), sha(bytes))

    /** Flips one byte of the biggest tmp file: the ciphertext no longer verifies. */
    fun corruptBiggestTmpFile() {
        val file = File(vaultRoot, "tmp").listFiles().orEmpty().maxBy { it.length() }
        val data = file.readBytes()
        data[data.size / 2] = (data[data.size / 2].toInt() xor 0x55).toByte()
        file.writeBytes(data)
    }

    fun sampleDetails() = MediaDetails(
        name = "IMG.jpg",
        relativePath = "DCIM/Camera/",
        size = 1,
        width = 4_000,
        height = 3_000,
        mimeType = "image/jpeg",
        takenAt = 1,
        make = "Acme",
        model = "Cam 1",
        iso = 200,
        aperture = 1.8,
        exposureSeconds = 0.01,
        focalLengthMm = 26.0,
        location = GeoPoint(37.5, -122.25),
    )
}

fun randomBytes(size: Int, seed: Long): ByteArray =
    ByteArray(size).also { Random(seed).nextBytes(it) }

fun sha(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

fun hex(data: ByteArray): String = data.joinToString("") { "%02x".format(it) }
