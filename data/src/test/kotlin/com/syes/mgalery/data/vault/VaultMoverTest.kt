package com.syes.mgalery.data.vault

import com.syes.mgalery.data.db.FavoriteEntity
import com.syes.mgalery.data.db.MEDIA_TYPE_VIDEO
import com.syes.mgalery.data.db.TagEntity
import com.syes.mgalery.data.db.VAULT_VOLUME
import com.syes.mgalery.data.db.VaultItemState
import com.syes.mgalery.data.db.VaultJobState
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaEntity
import com.syes.mgalery.data.testing.vaultItemEntity
import com.syes.mgalery.data.testing.vaultMediaEntity
import com.syes.mgalery.domain.model.MediaDetails
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class VaultMoverTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var db: VeilDatabase
    private lateinit var h: MoverHarness

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        h = MoverHarness(tmp.root, db)
    }

    @After
    fun tearDown() = db.close()

    private suspend fun tagIds(id: Long) = db.tagDao()
        .tagsOf(id, includeRegular = true, includePrivate = true).first().map { it.id }.toSet()

    private suspend fun vaultRowCount() = db.mediaDao().countExisting((-1_000L..-1L).toList())

    private suspend fun assertNothingWritten(originalId: Long, vaultId: Long) {
        assertNull(h.mediaDao.get(vaultId))
        assertNull(h.dao.item(vaultId))
        assertTrue(h.noFiles())
        assertNotNull(h.dao.job(originalId))
    }

    // --- 1. Happy path

    @Test
    fun `a photo moves in with its tags favorite metadata and thumbnail`() = runTest {
        val bytes = randomBytes(10_000, 1)
        val original = h.givenOriginal(1, bytes)
        val secret = db.tagDao().insert(TagEntity(name = "Secret", isPrivate = true))
        val trip = db.tagDao().insert(TagEntity(name = "Trip", isPrivate = false))
        db.tagDao().assign(listOf(1), listOf(secret, trip))
        h.mediaDao.addFavorite(FavoriteEntity(1, 77))
        h.mediaDao.carryTags(listOf(1))
        assertTrue(h.mediaDao.carriedTags().isNotEmpty())
        h.details.result = h.sampleDetails()
        val job = h.enqueue(1)
        val vaultId = job.vaultId

        val result = h.mover.moveIn(1)

        assertEquals(MoveInResult.Committed(vaultId), result)
        // Files: decrypt back to the original bytes and verify.
        assertEquals(setOf(job.fileName), h.names("items"))
        assertEquals(setOf(job.thumbName), h.names("thumbs"))
        assertTrue(h.names("tmp").isEmpty())
        assertArrayEquals(bytes, h.plain(vaultId, job.fileName))
        assertTrue(h.cipher.verify(h.storage.itemFile(job.fileName), vaultId, h.sealedOf(bytes)))
        val thumb = h.storage.thumbFile(job.thumbName).readBytes()
        assertArrayEquals(
            h.thumbnails.result,
            h.cipher.decryptBytes(thumb, vaultId, VaultCipher.Purpose.THUMBNAIL),
        )
        // The vault media row.
        val row = checkNotNull(h.mediaDao.get(vaultId))
        assertEquals(VAULT_VOLUME, row.volumeName)
        assertEquals("veil-vault://items/$vaultId", row.uri)
        assertEquals(PLACEHOLDER_PHOTO_NAME, row.name)
        assertNull(row.relativePath)
        assertTrue(row.isVault)
        assertFalse(row.isTrashed)
        assertTrue(row.isAvailable)
        assertEquals(bytes.size.toLong(), row.size)
        assertEquals(original.fingerprint, row.fingerprint)
        assertEquals(original.sortKey, row.sortKey)
        assertEquals(original.dateTaken, row.dateTaken)
        assertEquals(original.dateAdded, row.dateAdded)
        assertEquals(original.width, row.width)
        assertEquals(original.height, row.height)
        assertEquals(original.mimeType, row.mimeType)
        assertEquals(original.bucketId, row.bucketId)
        assertEquals(original.bucketName, row.bucketName)
        assertEquals(original.orientation, row.orientation)
        assertEquals(original.mediaType, row.mediaType)
        // Tags (regular and private) and the favorite.
        assertEquals(setOf(secret, trip), tagIds(vaultId))
        assertTrue(h.mediaDao.isFavorite(vaultId))
        // The item.
        val item = checkNotNull(h.dao.item(vaultId))
        assertEquals(VaultItemState.ENCRYPTED, item.state)
        assertEquals(1L, item.originalMediaId)
        assertEquals(original.uri, item.originalUri)
        assertEquals(original.volumeName, item.originalVolume)
        assertEquals(original.fingerprint, item.originalFingerprint)
        assertEquals(job.fileName, item.fileName)
        assertEquals(job.thumbName, item.thumbName)
        assertEquals(h.now, item.createdAt)
        // The metadata round-trips and holds the hash.
        val meta = VaultMeta.fromJsonBytes(
            h.cipher.decryptBytes(item.metaBlob, vaultId, VaultCipher.Purpose.META),
        )
        assertEquals("IMG_1.jpg", meta.name)
        assertEquals("DCIM/Camera/", meta.relativePath)
        assertEquals(hex(sha(bytes)), meta.sha256)
        assertEquals(bytes.size.toLong(), meta.plainSize)
        assertEquals("Acme", meta.make)
        assertEquals(37.5, meta.latitude)
        // The journal is gone, the original stays but is hidden, no tag carried.
        assertTrue(h.dao.jobs().isEmpty())
        assertEquals(original, h.mediaDao.get(1))
        assertEquals(setOf(secret, trip), tagIds(1))
        assertTrue(h.mediaDao.visibleIds(listOf(1), listOf(secret)).isEmpty())
        assertTrue(h.mediaDao.carriedTags().isEmpty())
    }

    @Test
    fun `a video moves in with its duration codec and placeholder name`() = runTest {
        val bytes = randomBytes(20_000, 2)
        val original = h.givenOriginal(
            2,
            bytes,
            mediaType = MEDIA_TYPE_VIDEO,
            mimeType = "video/mp4",
            durationMs = 12_000,
        )
        h.details.result = MediaDetails(
            name = "VID_2.mp4",
            relativePath = "DCIM/Camera/",
            size = 1,
            width = 1_920,
            height = 1_080,
            mimeType = "video/mp4",
            takenAt = 1,
            make = null,
            model = null,
            iso = null,
            aperture = null,
            exposureSeconds = null,
            focalLengthMm = null,
            location = null,
            durationMs = 12_000,
            videoCodec = "video/avc",
            frameRate = 30.0,
            bitrate = 8_000_000,
        )
        val job = h.enqueue(2)

        assertEquals(MoveInResult.Committed(job.vaultId), h.mover.moveIn(2))

        assertArrayEquals(bytes, h.plain(job.vaultId, job.fileName))
        val row = checkNotNull(h.mediaDao.get(job.vaultId))
        assertEquals(PLACEHOLDER_VIDEO_NAME, row.name)
        assertEquals(MEDIA_TYPE_VIDEO, row.mediaType)
        assertEquals(12_000L, row.durationMs)
        assertEquals("video/mp4", row.mimeType)
        assertEquals(original.fingerprint, row.fingerprint)
        val item = checkNotNull(h.dao.item(job.vaultId))
        val meta = VaultMeta.fromJsonBytes(
            h.cipher.decryptBytes(item.metaBlob, job.vaultId, VaultCipher.Purpose.META),
        )
        assertEquals("video/avc", meta.videoCodec)
        assertEquals(30.0, meta.frameRate)
        assertEquals(8_000_000L, meta.bitrate)
    }

    @Test
    fun `unreadable details and a missing thumbnail are not fatal`() = runTest {
        val bytes = randomBytes(5_000, 3)
        h.givenOriginal(3, bytes)
        h.details.failure = IllegalStateException("bad exif")
        h.thumbnails.result = null
        val job = h.enqueue(3)

        assertEquals(MoveInResult.Committed(job.vaultId), h.mover.moveIn(3))

        val item = checkNotNull(h.dao.item(job.vaultId))
        assertNull(item.thumbName)
        assertTrue(h.names("thumbs").isEmpty())
        assertTrue(h.names("tmp").isEmpty())
        val meta = VaultMeta.fromJsonBytes(
            h.cipher.decryptBytes(item.metaBlob, job.vaultId, VaultCipher.Purpose.META),
        )
        assertEquals("IMG_3.jpg", meta.name)
        assertNull(meta.make)
        assertNull(meta.latitude)
        assertEquals(hex(sha(bytes)), meta.sha256)
    }

    @Test
    fun `a throwing thumbnail maker is not fatal`() = runTest {
        h.givenOriginal(3)
        h.thumbnails.failure = IllegalStateException("decoder")
        val job = h.enqueue(3)

        assertEquals(MoveInResult.Committed(job.vaultId), h.mover.moveIn(3))
        assertNull(h.dao.item(job.vaultId)?.thumbName)
    }

    @Test
    fun `a vanished job is skipped`() = runTest {
        h.givenOriginal(1)

        assertEquals(MoveInResult.Skipped, h.mover.moveIn(1))
        assertTrue(h.noFiles())
    }

    // --- 2. Permanent failures

    private suspend fun assertPermanent(originalId: Long, vaultId: Long, reason: MoveFailure) {
        assertEquals(MoveInResult.Failed(reason, retryable = false), h.mover.moveIn(originalId))
        assertNothingWritten(originalId, vaultId)
        val job = checkNotNull(h.dao.job(originalId))
        assertEquals(VaultJobState.FAILED, job.state)
        assertEquals(reason.name, job.lastError)
    }

    @Test
    fun `a missing original fails permanently and writes nothing`() = runTest {
        h.givenOriginal(1)
        val job = h.enqueue(1)
        h.mediaDao.delete(listOf(1))

        assertPermanent(1, job.vaultId, MoveFailure.ORIGINAL_UNAVAILABLE)
        assertEquals(0, h.reader.opens)
    }

    @Test
    fun `a trashed original fails permanently`() = runTest {
        h.givenOriginal(1)
        val job = h.enqueue(1)
        h.mediaDao.upsert(listOf(mediaEntity(1, isTrashed = true)))

        assertPermanent(1, job.vaultId, MoveFailure.ORIGINAL_UNAVAILABLE)
        assertEquals(0, h.reader.opens)
    }

    @Test
    fun `an unavailable original fails permanently`() = runTest {
        h.givenOriginal(1)
        val job = h.enqueue(1)
        h.mediaDao.upsert(listOf(mediaEntity(1, isAvailable = false)))

        assertPermanent(1, job.vaultId, MoveFailure.ORIGINAL_UNAVAILABLE)
    }

    @Test
    fun `an original that is already a vault row fails permanently`() = runTest {
        h.givenOriginal(1)
        val job = h.enqueue(1)
        h.mediaDao.upsert(listOf(mediaEntity(1).copy(isVault = true)))

        assertPermanent(1, job.vaultId, MoveFailure.ORIGINAL_UNAVAILABLE)
    }

    @Test
    fun `an original whose size changed during the copy fails permanently`() = runTest {
        val original = h.givenOriginal(1, randomBytes(4_000, 1))
        h.reader.bytes[original.uri] = randomBytes(4_500, 2)
        val job = h.enqueue(1)

        assertPermanent(1, job.vaultId, MoveFailure.ORIGINAL_CHANGED)
        assertEquals(1, h.reader.opens)
    }

    @Test
    fun `an original that left the index before the commit fails permanently`() = runTest {
        h.givenOriginal(1)
        val job = h.enqueue(1)
        h.hook =
            { if (it == MoveStep.FILES_COMMITTED) runBlocking1 { h.mediaDao.delete(listOf(1)) } }

        assertPermanent(1, job.vaultId, MoveFailure.ORIGINAL_GONE)
    }

    @Test
    fun `an original whose fingerprint changed before the commit fails permanently`() = runTest {
        h.givenOriginal(1)
        val job = h.enqueue(1)
        h.hook = {
            if (it == MoveStep.FILES_COMMITTED) {
                runBlocking1 { h.mediaDao.upsert(listOf(mediaEntity(1, size = 123))) }
            }
        }

        assertPermanent(1, job.vaultId, MoveFailure.ORIGINAL_GONE)
        assertEquals(1, h.mediaDao.countExisting(listOf(1)))
    }

    // --- 3. Retryable failures

    @Test
    fun `a failed verification is retryable and never commits`() = runTest {
        val bytes = randomBytes(10_000, 1)
        h.givenOriginal(1, bytes)
        val job = h.enqueue(1)
        h.thumbnails.onMake = { h.corruptBiggestTmpFile() }
        var committedSteps = 0
        h.hook = { if (it >= MoveStep.VERIFIED) committedSteps++ }

        val result = h.mover.moveIn(1)

        assertEquals(MoveInResult.Failed(MoveFailure.VERIFY_FAILED, retryable = true), result)
        assertEquals(0, committedSteps)
        assertNothingWritten(1, job.vaultId)
        assertEquals(VaultJobState.FAILED, h.dao.job(1)?.state)
        assertEquals("VERIFY_FAILED", h.dao.job(1)?.lastError)
        // The next attempt starts from scratch and succeeds.
        h.thumbnails.onMake = null
        assertEquals(MoveInResult.Committed(job.vaultId), h.mover.moveIn(1))
        assertArrayEquals(bytes, h.plain(job.vaultId, job.fileName))
        assertEquals(2, h.reader.opens)
    }

    @Test
    fun `no space is retryable and writes nothing`() = runTest {
        h.givenOriginal(1)
        val job = h.enqueue(1)
        h.space = 0

        assertEquals(
            MoveInResult.Failed(MoveFailure.NO_SPACE, retryable = true),
            h.mover.moveIn(1),
        )
        assertNothingWritten(1, job.vaultId)
        assertEquals(0, h.reader.opens)
        assertEquals(VaultJobState.FAILED, h.dao.job(1)?.state)
        assertEquals("NO_SPACE", h.dao.job(1)?.lastError)

        h.space = Long.MAX_VALUE
        assertEquals(MoveInResult.Committed(job.vaultId), h.mover.moveIn(1))
    }

    @Test
    fun `a key failure while encrypting leaves the job queued for a retry`() = runTest {
        h.givenOriginal(1)
        val job = h.enqueue(1)
        h.keys.failStreaming = true

        assertEquals(
            MoveInResult.Failed(MoveFailure.KEYS_UNAVAILABLE, retryable = true),
            h.mover.moveIn(1),
        )

        assertNothingWritten(1, job.vaultId)
        assertEquals(VaultJobState.QUEUED, h.dao.job(1)?.state)
        h.keys.failStreaming = false
        assertEquals(MoveInResult.Committed(job.vaultId), h.mover.moveIn(1))
    }

    // --- 7. requireExistingKeys gate

    private suspend fun givenCommittedItemElsewhere() {
        h.mediaDao.upsert(listOf(vaultMediaEntity(-1000)))
        h.dao.insertItem(vaultItemEntity(-1000, originalMediaId = 900))
    }

    @Test
    fun `an empty vault proceeds without requiring existing keys`() = runTest {
        h.givenOriginal(1)
        val job = h.enqueue(1)
        h.keys.keysExist = false

        assertEquals(MoveInResult.Committed(job.vaultId), h.mover.moveIn(1))
        assertEquals(0, h.keys.requireCalls)
    }

    @Test
    fun `missing keys with an existing item fail retryably and create no keys`() = runTest {
        h.givenOriginal(1)
        val job = h.enqueue(1)
        givenCommittedItemElsewhere()
        h.keys.keysExist = false

        assertEquals(
            MoveInResult.Failed(MoveFailure.KEYS_UNAVAILABLE, retryable = true),
            h.mover.moveIn(1),
        )

        assertEquals(0, h.keys.streamingCalls)
        assertEquals(0, h.reader.opens)
        assertEquals(VaultJobState.QUEUED, h.dao.job(1)?.state)
        assertNothingWritten(1, job.vaultId)
        // The keys come back: the very same job goes through.
        h.keys.keysExist = true
        assertEquals(MoveInResult.Committed(job.vaultId), h.mover.moveIn(1))
    }

    @Test
    fun `missing keys with another journaled job fail retryably`() = runTest {
        h.givenOriginal(1)
        h.givenOriginal(2)
        h.enqueue(1)
        h.enqueue(2)
        h.keys.keysExist = false

        assertEquals(
            MoveInResult.Failed(MoveFailure.KEYS_UNAVAILABLE, retryable = true),
            h.mover.moveIn(1),
        )
        assertEquals(0, h.keys.streamingCalls)
    }

    @Test
    fun `missing keys with files in the vault directory fail retryably`() = runTest {
        h.givenOriginal(1)
        h.enqueue(1)
        File(tmp.root, "vault/items").mkdirs()
        File(tmp.root, "vault/items/${"a".repeat(32)}").writeBytes(byteArrayOf(1))
        h.keys.keysExist = false

        assertEquals(
            MoveInResult.Failed(MoveFailure.KEYS_UNAVAILABLE, retryable = true),
            h.mover.moveIn(1),
        )
        assertEquals(0, h.keys.streamingCalls)
        assertEquals(1, h.names("items").size)
    }

    @Test
    fun `existing keys with existing data proceed`() = runTest {
        h.givenOriginal(1)
        val job = h.enqueue(1)
        givenCommittedItemElsewhere()

        assertEquals(MoveInResult.Committed(job.vaultId), h.mover.moveIn(1))
        assertEquals(1, h.keys.requireCalls)
        assertEquals(2, vaultRowCount())
    }
}

/** Runs a suspend DAO call from a plain (non-suspend) probe callback. */
private fun <T> runBlocking1(block: suspend () -> T): T = kotlinx.coroutines.runBlocking { block() }
