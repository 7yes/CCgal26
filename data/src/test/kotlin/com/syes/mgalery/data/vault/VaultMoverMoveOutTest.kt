package com.syes.mgalery.data.vault

import com.syes.mgalery.data.db.FavoriteEntity
import com.syes.mgalery.data.db.MEDIA_TYPE_VIDEO
import com.syes.mgalery.data.db.RestoreStart
import com.syes.mgalery.data.db.TagEntity
import com.syes.mgalery.data.db.VaultItemState
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.domain.model.MediaType
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** `VaultMover.moveOut`: a SECURED item comes back into the public gallery. */
@RunWith(RobolectricTestRunner::class)
class VaultMoverMoveOutTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var db: VeilDatabase
    private lateinit var h: MoverHarness
    private val bytes = randomBytes(150_000, 21)

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        h = MoverHarness(tmp.root, db)
    }

    @After
    fun tearDown() = db.close()

    /** A SECURED item that [begin]s restoring. */
    private suspend fun restoring(
        originalId: Long = 1,
        content: ByteArray = bytes,
        mediaType: Int = com.syes.mgalery.data.db.MEDIA_TYPE_IMAGE,
        mimeType: String = "image/jpeg",
    ): Long {
        val vaultId = h.givenSecured(originalId, content, mediaType, mimeType)
        assertEquals(RestoreStart.STARTED, h.dao.beginRestore(vaultId))
        return vaultId
    }

    private suspend fun assertFailedKeepingVault(
        vaultId: Long,
        result: MoveOutResult,
        reason: RestoreFailure,
        retryable: Boolean,
    ) {
        assertEquals(MoveOutResult.Failed(reason, retryable), result)
        val item = checkNotNull(h.dao.item(vaultId))
        assertEquals(VaultItemState.RESTORING, item.state)
        assertEquals(reason.name, item.lastError)
        assertEquals(1, item.restoreAttempts)
        assertNull(item.restoreUri)
        // The encrypted copy is never deleted by a failed restore.
        assertTrue(h.storage.itemFile(item.fileName).exists())
        assertNotNull(h.mediaDao.get(vaultId))
        // The pending row Veil inserted is gone, and nothing public shows up in the index.
        assertTrue(h.writer.liveRows.isEmpty())
        assertTrue(h.mediaDao.idsIn("external_primary").isEmpty())
    }

    private fun corruptVaultFile(vaultId: Long) {
        val name = checkNotNull(runBlocking { h.dao.item(vaultId) }).fileName
        val file = h.storage.itemFile(name)
        val data = file.readBytes()
        data[data.size / 2] = (data[data.size / 2].toInt() xor 0x55).toByte()
        file.writeBytes(data)
    }

    private fun replaceMeta(vaultId: Long, blob: ByteArray) {
        db.openHelper.writableDatabase
            .execSQL("UPDATE vault_item SET metaBlob = ? WHERE mediaId = ?", arrayOf(blob, vaultId))
    }

    // --- Happy paths

    @Test
    fun `restores a photo with its name, type, date and folder, tags and favorite`() = runTest {
        val vaultId = restoring()
        val beach = db.tagDao().insert(
            TagEntity(name = "Beach", isPrivate = false, isBuiltIn = false),
        )
        db.tagDao().assign(listOf(vaultId), listOf(beach))
        h.mediaDao.addFavorite(FavoriteEntity(vaultId, 7))
        val item = checkNotNull(h.dao.item(vaultId))

        val result = h.mover.moveOut(vaultId)

        val newId = (result as MoveOutResult.Restored).newMediaId
        val written = h.writer.inserted.single()
        assertEquals("IMG_1.jpg", written.spec.displayName)
        assertEquals("image/jpeg", written.spec.mimeType)
        assertEquals(MediaType.Image, written.spec.mediaType)
        assertEquals("DCIM/Camera/", written.spec.relativePath)
        assertEquals(1_000L, written.spec.takenAtMillis)
        assertTrue(written.published)
        assertArrayEquals(bytes, written.bytes)
        // Indexed as a normal photo, visible in the grid queries.
        val row = checkNotNull(h.mediaDao.get(newId))
        assertEquals(false, row.isVault)
        assertEquals("IMG_1.jpg", row.name)
        assertEquals(listOf(newId), h.mediaDao.visibleIds(listOf(newId), emptyList()))
        // Regular tag and favorite moved; no private tag; nothing carried.
        assertEquals(
            listOf(beach),
            db.tagDao().tagsOf(newId, includeRegular = true, includePrivate = true).first()
                .map { it.id },
        )
        assertTrue(h.mediaDao.isFavorite(newId))
        assertTrue(h.mediaDao.carriedTags().isEmpty())
        // The vault row, the item and BOTH files are gone.
        assertNull(h.mediaDao.get(vaultId))
        assertNull(h.dao.item(vaultId))
        assertTrue(h.noFiles())
        assertEquals(setOf<String>(), h.dao.fileNames())
        assertTrue(item.fileName.isNotEmpty())
        assertTrue(h.writer.deleted.isEmpty())
    }

    @Test
    fun `restores a video`() = runTest {
        val content = randomBytes(90_000, 4)
        val vaultId = restoring(2, content, MEDIA_TYPE_VIDEO, "video/mp4")

        val result = h.mover.moveOut(vaultId)

        val newId = (result as MoveOutResult.Restored).newMediaId
        val written = h.writer.inserted.single()
        assertEquals(MediaType.Video, written.spec.mediaType)
        assertEquals("video/mp4", written.spec.mimeType)
        assertArrayEquals(content, written.bytes)
        assertEquals(MEDIA_TYPE_VIDEO, h.mediaDao.get(newId)?.mediaType)
        assertTrue(h.noFiles())
    }

    @Test
    fun `stores the pending uri before the first byte is written`() = runTest {
        val vaultId = restoring()
        var seen: String? = null
        h.writer.onWrite = {
            if (seen == null) seen = runBlocking { h.dao.item(vaultId)?.restoreUri }
        }

        h.mover.moveOut(vaultId)

        assertEquals(h.writer.inserted.single().pending.uri, seen)
    }

    @Test
    fun `an empty file is restored too`() = runTest {
        val vaultId = restoring(3, ByteArray(0))

        val result = h.mover.moveOut(vaultId)

        assertTrue(result is MoveOutResult.Restored)
        assertEquals(0, h.writer.inserted.single().bytes.size)
    }

    @Test
    fun `the original folder is offered to the writer and its fallback is the writer's`() =
        runTest {
            val photo = restoring(1)
            val video = restoring(2, bytes, MEDIA_TYPE_VIDEO, "video/mp4")
            h.writer.rejects = { it == "DCIM/Camera/" }

            h.mover.moveOut(photo)
            h.mover.moveOut(video)

            val (p, v) = h.writer.inserted
            assertEquals("DCIM/Camera/", p.spec.relativePath)
            assertEquals("Pictures/Veil/", p.path)
            assertEquals("Movies/Veil/", v.path)
        }

    @Test
    fun `each item is written under its own original name, unaltered`() = runTest {
        val a = restoring(1)
        val b = restoring(1 + 100, bytes)

        h.mover.moveOut(a)
        h.mover.moveOut(b)

        assertEquals(
            listOf("IMG_1.jpg", "IMG_101.jpg"),
            h.writer.inserted.map {
                it.spec.displayName
            },
        )
    }

    // --- Not applicable

    @Test
    fun `an item that is not RESTORING or unknown is skipped untouched`() = runTest {
        val vaultId = h.givenSecured(1, bytes)

        assertEquals(MoveOutResult.Skipped, h.mover.moveOut(vaultId))
        assertEquals(MoveOutResult.Skipped, h.mover.moveOut(-999))

        assertEquals(VaultItemState.SECURED, h.dao.item(vaultId)?.state)
        assertTrue(h.writer.inserted.isEmpty())
        assertEquals(0, h.keys.requireCalls)
    }

    // --- Failures keep the vault copy

    @Test
    fun `the key gate runs first and a missing key keeps everything`() = runTest {
        val vaultId = restoring()
        h.keys.keysExist = false

        val result = h.mover.moveOut(vaultId)

        assertFailedKeepingVault(vaultId, result, RestoreFailure.KEYS_UNAVAILABLE, true)
        assertTrue(h.writer.inserted.isEmpty())
    }

    @Test
    fun `no space fails retryably before anything is inserted`() = runTest {
        val vaultId = restoring()
        h.externalSpace = bytes.size - 1L

        val result = h.mover.moveOut(vaultId)

        assertFailedKeepingVault(vaultId, result, RestoreFailure.NO_SPACE, true)
        assertTrue(h.writer.inserted.isEmpty())
    }

    @Test
    fun `exactly enough space is enough`() = runTest {
        val vaultId = restoring()
        h.externalSpace = bytes.size.toLong()

        assertTrue(h.mover.moveOut(vaultId) is MoveOutResult.Restored)
    }

    @Test
    fun `a writer that returns different bytes fails verification and deletes the row`() = runTest {
        val vaultId = restoring()
        h.writer.readBackOverride = { it.copyOf().also { d -> d[10] = (d[10] + 1).toByte() } }

        val result = h.mover.moveOut(vaultId)

        assertFailedKeepingVault(vaultId, result, RestoreFailure.VERIFY_FAILED, true)
        assertEquals(1, h.writer.deleted.size)
    }

    @Test
    fun `a size or hash different from the metadata fails verification`() = runTest {
        val vaultId = restoring()
        val meta = VaultMeta.fromJsonBytes(
            h.cipher.decryptBytes(
                checkNotNull(h.dao.item(vaultId)).metaBlob,
                vaultId,
                VaultCipher.Purpose.META,
            ),
        )
        val wrong = meta.copy(sha256 = "00".repeat(32))
        replaceMeta(
            vaultId,
            h.cipher.encryptBytes(wrong.toJsonBytes(), vaultId, VaultCipher.Purpose.META),
        )

        val result = h.mover.moveOut(vaultId)

        assertFailedKeepingVault(vaultId, result, RestoreFailure.VERIFY_FAILED, true)
        assertEquals(1, h.writer.deleted.size)
    }

    @Test
    fun `a tampered vault file is corrupt, permanent, and kept`() = runTest {
        val vaultId = restoring()
        corruptVaultFile(vaultId)

        val result = h.mover.moveOut(vaultId)

        assertFailedKeepingVault(vaultId, result, RestoreFailure.VAULT_FILE_CORRUPT, false)
        assertEquals(1, h.writer.deleted.size)
    }

    @Test
    fun `a truncated vault file is corrupt too`() = runTest {
        val vaultId = restoring()
        val file = h.storage.itemFile(checkNotNull(h.dao.item(vaultId)).fileName)
        file.writeBytes(file.readBytes().copyOf((file.length() / 2).toInt()))

        val result = h.mover.moveOut(vaultId)

        assertFailedKeepingVault(vaultId, result, RestoreFailure.VAULT_FILE_CORRUPT, false)
    }

    @Test
    fun `unreadable metadata is permanent and nothing is inserted`() = runTest {
        val vaultId = restoring()
        replaceMeta(vaultId, byteArrayOf(9, 9, 9))

        val result = h.mover.moveOut(vaultId)

        assertFailedKeepingVault(vaultId, result, RestoreFailure.META_UNREADABLE, false)
        assertTrue(h.writer.inserted.isEmpty())
    }

    @Test
    fun `metadata that decrypts but is not valid is unreadable`() = runTest {
        val vaultId = restoring()
        replaceMeta(
            vaultId,
            h.cipher.encryptBytes("not json".toByteArray(), vaultId, VaultCipher.Purpose.META),
        )

        val result = h.mover.moveOut(vaultId)

        assertFailedKeepingVault(vaultId, result, RestoreFailure.META_UNREADABLE, false)
    }

    @Test
    fun `a published file that never reaches the index fails retryably and is removed`() = runTest {
        val vaultId = restoring()
        h.writer.hidePublishedFromSource = true

        val result = h.mover.moveOut(vaultId)

        assertFailedKeepingVault(vaultId, result, RestoreFailure.NOT_INDEXED, true)
        assertEquals(1, h.writer.deleted.size)
    }

    @Test
    fun `a refused insert fails retryably`() = runTest {
        val vaultId = restoring()
        h.writer.failInsert = true

        val result = h.mover.moveOut(vaultId)

        assertFailedKeepingVault(vaultId, result, RestoreFailure.IO_ERROR, true)
    }

    @Test
    fun `a refused publish fails retryably and deletes the row`() = runTest {
        val vaultId = restoring()
        h.writer.failPublish = true

        val result = h.mover.moveOut(vaultId)

        assertFailedKeepingVault(vaultId, result, RestoreFailure.IO_ERROR, true)
        assertEquals(1, h.writer.deleted.size)
    }

    @Test
    fun `a retry after a failure counts attempts and then succeeds`() = runTest {
        val vaultId = restoring()
        h.externalSpace = 0
        h.mover.moveOut(vaultId)
        h.mover.moveOut(vaultId)
        assertEquals(2, h.dao.item(vaultId)?.restoreAttempts)

        h.externalSpace = Long.MAX_VALUE
        assertTrue(h.mover.moveOut(vaultId) is MoveOutResult.Restored)
        assertNull(h.dao.item(vaultId))
    }

    // --- Stop

    @Test
    fun `stopped mid-write deletes the pending row, stays RESTORING and is not an attempt`() =
        runTest {
            val big = randomBytes(400_000, 77)
            val vaultId = restoring(4, big)
            var checks = 0

            val result = h.mover.moveOut(vaultId) { ++checks < 3 }

            assertEquals(MoveOutResult.Stopped, result)
            val item = checkNotNull(h.dao.item(vaultId))
            assertEquals(VaultItemState.RESTORING, item.state)
            assertEquals(0, item.restoreAttempts)
            assertNull(item.lastError)
            assertNull(item.restoreUri)
            assertTrue(h.writer.liveRows.isEmpty())
            assertEquals(1, h.writer.deleted.size)
            assertTrue(h.storage.itemFile(item.fileName).exists())

            // The next run completes it.
            assertTrue(h.mover.moveOut(vaultId) is MoveOutResult.Restored)
        }

    @Test
    fun `stopped between steps behaves the same`() = runTest {
        val vaultId = restoring()
        var stop = false
        h.outHook = { if (it == MoveOutStep.WRITTEN) stop = true }

        val result = h.mover.moveOut(vaultId) { !stop }

        assertEquals(MoveOutResult.Stopped, result)
        assertTrue(h.writer.liveRows.isEmpty())
        assertEquals(0, h.dao.item(vaultId)?.restoreAttempts)
        assertEquals(VaultItemState.RESTORING, h.dao.item(vaultId)?.state)
    }

    @Test
    fun `no vault file is deleted before the item is finished`() = runTest {
        val vaultId = restoring()
        val file = h.storage.itemFile(checkNotNull(h.dao.item(vaultId)).fileName)
        var existedAtFinish = false
        h.outHook = { if (it == MoveOutStep.INDEXED) existedAtFinish = file.exists() }

        h.mover.moveOut(vaultId)

        assertTrue(existedAtFinish)
        assertTrue(!File(file.path).exists())
    }
}
