package com.syes.mgalery.data.vault

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.syes.mgalery.data.db.FavoriteEntity
import com.syes.mgalery.data.db.TagEntity
import com.syes.mgalery.data.db.VaultItemState
import com.syes.mgalery.data.db.VaultJobState
import com.syes.mgalery.domain.model.ConsentKind
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Random
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/** moveIn / moveOut / VaultOriginals on the real Keystore, filesystem, MediaStore and Room. */
@RunWith(AndroidJUnit4::class)
class VaultCycleRealTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val rig = RealStackRig(context)
    private val dao get() = rig.db.vaultDao()
    private val mediaDao get() = rig.db.mediaDao()
    private val tagDao get() = rig.db.tagDao()
    private val marker = ByteArray(64).also { Random(99).nextBytes(it) }

    @After
    fun cleanUp() = rig.cleanUp()

    private fun jpeg(): ByteArray {
        val bitmap = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(0xFF3366CC.toInt())
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
        bitmap.recycle()
        val file = File.createTempFile("veil_it_exif", ".jpg", context.cacheDir)
        try {
            file.writeBytes(out.toByteArray())
            ExifInterface(file).apply {
                setAttribute(ExifInterface.TAG_MAKE, "VeilMake")
                setAttribute(ExifInterface.TAG_MODEL, "VeilModel")
                setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2017:07:14 02:40:00")
                setAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, "200")
                saveAttributes()
            }
            return file.readBytes() + marker
        } finally {
            file.delete()
        }
    }

    private fun idOf(uri: Uri) = android.content.ContentUris.parseId(uri)

    private fun contains(haystack: ByteArray, needle: ByteArray): Boolean {
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            return true
        }
        return false
    }

    /** Simulates the user's consent: the owner deletes the original, MediaStore-side. */
    private fun consentDelete(originalUri: String) {
        assertEquals(1, rig.resolver.delete(Uri.parse(originalUri), null, null))
    }

    /**
     * One private tag per test. Since the Task 17 review fix an ENCRYPTED item without a private tag
     * is never offered for deletion (its original is given back), so every move-in that goes on to
     * `secure()` needs one; a restore needs it removed again ([unprivate]).
     */
    private val privateTagId: Long by lazy {
        runBlocking { tagDao.insert(TagEntity(name = "pt_${rig.runId}", isPrivate = true)) }
    }

    private suspend fun makePrivate(originalId: Long) =
        tagDao.assign(listOf(originalId), listOf(privateTagId))

    private suspend fun unprivate(vaultId: Long) =
        tagDao.remove(listOf(vaultId), listOf(privateTagId))

    /** Insert, index, tag private, enqueue, move in; returns (original id, vault id). */
    private fun moveIn(name: String, bytes: ByteArray): Pair<Long, Long> = runBlocking {
        val uri = rig.insert(name, bytes)
        val id = idOf(uri)
        assertTrue(rig.syncer.index(MediaStore.getVolumeName(uri), listOf(id)))
        makePrivate(id)
        assertEquals(1, rig.repo.enqueueMoveIn(listOf(id)))
        val result = rig.newMover().moveIn(id)
        assertTrue("$result", result is MoveInResult.Committed)
        id to (result as MoveInResult.Committed).vaultId
    }

    private fun secure(originalId: Long) = runBlocking {
        val original = checkNotNull(mediaDao.get(originalId))
        val request = checkNotNull(rig.originals.request())
        assertTrue(originalId in request.mediaIds)
        consentDelete(original.uri)
        assertEquals(1, rig.originals.complete(request, granted = true))
    }

    @Test
    fun fullCycleWithAPhoto() = runBlocking<Unit> {
        val bytes = jpeg()
        val uri = rig.insert("${rig.prefix}30.jpg", bytes)
        val id = idOf(uri)
        rig.syncer.sync()
        val original = checkNotNull(mediaDao.get(id))
        // Android surprise: MediaStore leaves DATE_TAKEN null for a file an app published, even with
        // an EXIF date, and a restore cannot set it (see MediaStoreWriterRealTest).
        val taken = original.dateTaken
        val priv = tagDao.insert(TagEntity(name = "p_${rig.runId}", isPrivate = true))
        val regular = tagDao.insert(TagEntity(name = "r_${rig.runId}", isPrivate = false))
        tagDao.assign(listOf(id), listOf(priv, regular))
        mediaDao.addFavorite(FavoriteEntity(id, 1L))

        assertEquals(1, rig.repo.enqueueMoveIn(listOf(id)))
        val committed = rig.newMover().moveIn(id)
        val vaultId = (committed as MoveInResult.Committed).vaultId
        assertTrue(vaultId < 0)

        // Vault row, files, plaintext audit.
        val item = checkNotNull(dao.item(vaultId))
        assertEquals(VaultItemState.ENCRYPTED, item.state)
        assertTrue(checkNotNull(mediaDao.get(vaultId)).isVault)
        val itemFile = rig.storage.itemFile(item.fileName)
        assertTrue(itemFile.isFile)
        assertArrayEquals(bytes, rig.cipher.openStream(itemFile, vaultId).use { it.readBytes() })
        val thumbBlob = rig.storage.thumbFile(checkNotNull(item.thumbName)).readBytes()
        val thumb = rig.cipher.decryptBytes(thumbBlob, vaultId, VaultCipher.Purpose.THUMBNAIL)
        assertNotNull(BitmapFactory.decodeByteArray(thumb, 0, thumb.size))
        val meta = VaultMeta.fromJsonBytes(
            rig.cipher.decryptBytes(item.metaBlob, vaultId, VaultCipher.Purpose.META),
        )
        assertEquals("${rig.prefix}30.jpg", meta.name)
        assertEquals("VeilMake", meta.make)
        assertEquals(bytes.size.toLong(), meta.plainSize)
        for (file in rig.vaultFilesCreated()) {
            assertFalse("plaintext in ${file.name}", contains(file.readBytes(), marker))
        }
        assertEquals(
            2,
            tagDao.tagsOf(vaultId, includeRegular = true, includePrivate = true).first().size,
        )
        assertTrue(mediaDao.isFavorite(vaultId))

        // The original is untouched until consent.
        assertTrue(rig.writer.exists(original.uri))
        val request = checkNotNull(rig.originals.request())
        assertEquals(ConsentKind.VAULT_ORIGINALS, request.kind)
        assertEquals(listOf(id), request.mediaIds)
        consentDelete(original.uri)
        assertEquals(1, rig.originals.complete(request, granted = true))
        assertEquals(VaultItemState.SECURED, dao.item(vaultId)!!.state)
        assertNull(mediaDao.get(id))
        rig.db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM carried_tags").use {
            it.moveToFirst()
            assertEquals(0, it.getInt(0))
        }

        // Move out: the private tag is removed first (the undo of the tag).
        tagDao.remove(listOf(vaultId), listOf(priv))
        assertEquals(1, rig.repo.enqueueMoveOut(listOf(vaultId)).handled)
        val restored = rig.newMover().moveOut(vaultId)
        val newId = (restored as MoveOutResult.Restored).newMediaId

        val row = checkNotNull(rig.rows().firstOrNull { it.id == newId })
        assertEquals(0, row.pending)
        assertEquals("${rig.prefix}30.jpg", row.name)
        assertEquals("Pictures/VeilIt/", row.relativePath)
        // The restore tries to put DATE_TAKEN back; MediaProvider may ignore it. If the restored
        // row carries one, it is the original's.
        row.dateTaken?.let { assertEquals(taken, it) }
        mediaDao.get(newId)!!.dateTaken?.let { assertEquals(taken, it) }
        // What the real MediaProvider did (evidence for Task 25), checked for consistency only: the
        // test does not depend on the provider's behavior.
        val outcome = restored.dateRestored
        println(
            "DATE_TAKEN restore outcome: $outcome (original $taken, restored row ${row.dateTaken})",
        )
        when {
            taken == null -> assertEquals(DateRestore.NOT_NEEDED, outcome)

            row.dateTaken == taken -> assertTrue(
                "$outcome",
                outcome == DateRestore.RESTORED || outcome == DateRestore.NOT_NEEDED,
            )

            else -> assertEquals(DateRestore.IGNORED, outcome)
        }
        assertEquals(
            MessageDigest.getInstance("SHA-256").digest(bytes).hex(),
            rig.sha256Of(rig.contentUri(newId)),
        )
        assertNotNull(mediaDao.get(newId))
        val tags = tagDao.tagsOf(newId, includeRegular = true, includePrivate = true).first()
        assertEquals(listOf(regular), tags.map { it.id })
        assertTrue(mediaDao.isFavorite(newId))
        assertNull(dao.item(vaultId))
        assertNull(mediaDao.get(vaultId))
        assertFalse(itemFile.exists())
        assertTrue(rig.vaultFilesCreated().isEmpty())
    }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    @Test
    fun aLargeFileStreamsThroughTheWholeStack() = runBlocking<Unit> {
        val total = 40L * 1024 * 1024
        val seed = 4242L

        // Never held in memory: regenerated from the seed wherever it is needed.
        fun stream(out: java.io.OutputStream) {
            val random = Random(seed)
            val buf = ByteArray(256 * 1024)
            var left = total
            while (left > 0) {
                random.nextBytes(buf)
                val n = minOf(left, buf.size.toLong()).toInt()
                out.write(buf, 0, n)
                left -= n
            }
        }
        val digest = MessageDigest.getInstance("SHA-256")
        stream(object : java.io.OutputStream() {
            override fun write(b: Int) = digest.update(b.toByte())

            override fun write(b: ByteArray, off: Int, len: Int) = digest.update(b, off, len)
        })
        val expectedBytes = digest.digest()
        val expected = expectedBytes.hex()

        val runtime = Runtime.getRuntime()
        System.gc()
        val baseline = runtime.totalMemory() - runtime.freeMemory()
        var peak = baseline
        val sampler = Thread {
            while (!Thread.currentThread().isInterrupted) {
                peak = maxOf(peak, runtime.totalMemory() - runtime.freeMemory())
                try {
                    Thread.sleep(50)
                } catch (_: InterruptedException) {
                    return@Thread
                }
            }
        }.also { it.start() }
        val started = System.nanoTime()

        val uri = rig.insert("${rig.prefix}40.jpg") { stream(it) }
        val id = idOf(uri)
        assertTrue(rig.syncer.index(MediaStore.getVolumeName(uri), listOf(id)))
        assertEquals(total, mediaDao.get(id)!!.size)
        makePrivate(id)
        assertEquals(1, rig.repo.enqueueMoveIn(listOf(id)))
        val vaultId = (rig.newMover().moveIn(id) as MoveInResult.Committed).vaultId

        val item = checkNotNull(dao.item(vaultId))
        val encryptedSize = rig.storage.itemFile(item.fileName).length()
        assertTrue("overhead too small: $encryptedSize", encryptedSize > total)
        assertTrue("overhead too big: $encryptedSize", encryptedSize < total + total / 50)
        assertNull("random bytes have no thumbnail", item.thumbName)
        val sealed = VaultCipher.Sealed(total, expectedBytes)
        assertTrue(rig.cipher.verify(rig.storage.itemFile(item.fileName), vaultId, sealed))

        secure(id)
        unprivate(vaultId)
        assertEquals(1, rig.repo.enqueueMoveOut(listOf(vaultId)).handled)
        val newId = (rig.newMover().moveOut(vaultId) as MoveOutResult.Restored).newMediaId
        assertEquals(expected, rig.sha256Of(rig.contentUri(newId)))
        assertEquals(total, rig.rows().first { it.id == newId }.size)

        val seconds = (System.nanoTime() - started) / 1e9
        sampler.interrupt()
        sampler.join()
        val peakMb = (peak - baseline) / (1024 * 1024)
        android.util.Log.i(
            "VaultCycleRealTest",
            "large file: ${"%.1f".format(seconds)} s, heap peak +$peakMb MB",
        )
        assertTrue("took $seconds s", seconds < 60)
        assertTrue("heap grew by $peakMb MB", peakMb < 120)
    }

    @Test
    fun aMoveInCrashedAfterCopiedResumesOnANewMover() = runBlocking<Unit> {
        val bytes = jpeg()
        val uri = rig.insert("${rig.prefix}50.jpg", bytes)
        val id = idOf(uri)
        assertTrue(rig.syncer.index(MediaStore.getVolumeName(uri), listOf(id)))
        assertEquals(1, rig.repo.enqueueMoveIn(listOf(id)))
        rig.inHook = { if (it == MoveStep.COPIED) throw CrashAt("after $it") }
        try {
            rig.newMover().moveIn(id)
            fail("the probe must crash the move")
        } catch (_: CrashAt) {
            // A process death.
        }
        assertNotNull(dao.job(id))

        rig.inHook = null
        val vaultId = (rig.newMover().moveIn(id) as MoveInResult.Committed).vaultId
        assertNull(dao.job(id))
        assertEquals(1, dao.itemsByState(VaultItemState.ENCRYPTED).size)
        assertArrayEquals(
            bytes,
            rig.cipher.openStream(rig.storage.itemFile(dao.item(vaultId)!!.fileName), vaultId)
                .use { it.readBytes() },
        )
        assertEquals(
            "one item file and its thumbnail, no leftovers",
            2,
            rig.vaultFilesCreated().size,
        )
        assertTrue(rig.newMover().moveIn(id) is MoveInResult.Skipped)
    }

    @Test
    fun aPublishedButUnfinishedRestoreLeavesExactlyOneRestoredRow() = runBlocking<Unit> {
        val bytes = jpeg()
        val (originalId, vaultId) = moveIn("${rig.prefix}51.jpg", bytes)
        secure(originalId)
        unprivate(vaultId)
        assertEquals(1, rig.repo.enqueueMoveOut(listOf(vaultId)).handled)
        rig.outHook = { if (it == MoveOutStep.PUBLISHED) throw CrashAt("after $it") }
        try {
            rig.newMover().moveOut(vaultId)
            fail("the probe must crash the restore")
        } catch (_: CrashAt) {
            // A process death with a published, unindexed copy.
        }
        assertEquals(1, rig.rows().size)
        assertNotNull(dao.item(vaultId)!!.restoreUri)

        rig.outHook = null
        val newId = (rig.newMover().moveOut(vaultId) as MoveOutResult.Restored).newMediaId
        val rows = rig.rows()
        assertEquals(1, rows.size)
        assertEquals(newId, rows.single().id)
        assertEquals(0, rows.single().pending)
        assertEquals("${rig.prefix}51.jpg", rows.single().name)
        assertEquals(
            MessageDigest.getInstance("SHA-256").digest(bytes).hex(),
            rig.sha256Of(rig.contentUri(newId)),
        )
        assertNull(dao.item(vaultId))
    }

    @Test
    fun aTamperedVaultFileFailsTheRestoreCleanly() = runBlocking<Unit> {
        val (originalId, vaultId) = moveIn("${rig.prefix}60.jpg", jpeg())
        secure(originalId)
        unprivate(vaultId)
        assertEquals(1, rig.repo.enqueueMoveOut(listOf(vaultId)).handled)
        val file = rig.storage.itemFile(dao.item(vaultId)!!.fileName)
        val before = file.length()
        RandomAccessFile(file, "rw").use {
            it.seek(before / 2)
            val b = it.read()
            it.seek(before / 2)
            it.write(b xor 0x55)
        }

        val result = rig.newMover().moveOut(vaultId)

        assertEquals(MoveOutResult.Failed(RestoreFailure.VAULT_FILE_CORRUPT, false), result)
        assertTrue("the pending row is gone", rig.rows().isEmpty())
        val item = checkNotNull(dao.item(vaultId))
        assertEquals(VaultItemState.RESTORING, item.state)
        assertEquals("VAULT_FILE_CORRUPT", item.lastError)
        assertNull(item.restoreUri)
        assertTrue(file.isFile)
        assertEquals(before, file.length())
    }

    @Test
    fun aRevokedLocationPermissionKeepsTheJobQueuedUntilItIsGranted() = runBlocking<Unit> {
        val bytes = jpeg()
        val uri = rig.insert("${rig.prefix}80.jpg", bytes)
        val id = idOf(uri)
        assertTrue(rig.syncer.index(MediaStore.getVolumeName(uri), listOf(id)))
        assertEquals(1, rig.repo.enqueueMoveIn(listOf(id)))
        val originalHash = rig.sha256Of(uri)

        rig.locationDenied = true
        try {
            val result = rig.newMover().moveIn(id)

            assertEquals(MoveInResult.Failed(MoveFailure.LOCATION_ACCESS_NEEDED, true), result)
            assertEquals(VaultJobState.QUEUED, dao.job(id)!!.state)
            assertTrue("no vault files", rig.vaultFilesCreated().isEmpty())
            assertTrue(rig.writer.exists(uri.toString()))
            assertEquals(originalHash, rig.sha256Of(uri))
            assertNull(dao.item(dao.job(id)!!.vaultId))
        } finally {
            rig.locationDenied = false
        }

        val committed = rig.newMover().moveIn(id)
        val vaultId = (committed as MoveInResult.Committed).vaultId
        assertNull(dao.job(id))
        assertArrayEquals(
            bytes,
            rig.cipher.openStream(rig.storage.itemFile(dao.item(vaultId)!!.fileName), vaultId)
                .use { it.readBytes() },
        )
    }

    @Test
    fun aCancellationRightAfterTheMoveInCommitKeepsTheCommittedItem() = runBlocking<Unit> {
        val bytes = jpeg()
        val uri = rig.insert("${rig.prefix}81.jpg", bytes)
        val id = idOf(uri)
        assertTrue(rig.syncer.index(MediaStore.getVolumeName(uri), listOf(id)))
        assertEquals(1, rig.repo.enqueueMoveIn(listOf(id)))
        val vaultId = dao.job(id)!!.vaultId
        rig.inHook = {
            if (it == MoveStep.DB_COMMITTED) throw kotlinx.coroutines.CancellationException("late")
        }

        rig.newMover().moveIn(id)

        val item = checkNotNull(dao.item(vaultId))
        assertEquals(VaultItemState.ENCRYPTED, item.state)
        val file = rig.storage.itemFile(item.fileName)
        assertTrue(file.isFile)
        assertArrayEquals(bytes, rig.cipher.openStream(file, vaultId).use { it.readBytes() })
        assertNull(dao.job(id))
        assertTrue(rig.writer.exists(uri.toString()))
    }

    @Test
    fun aCancellationRightAfterTheMoveOutFinishKeepsTheRestoredFile() = runBlocking<Unit> {
        val bytes = jpeg()
        val (originalId, vaultId) = moveIn("${rig.prefix}82.jpg", bytes)
        secure(originalId)
        unprivate(vaultId)
        assertEquals(1, rig.repo.enqueueMoveOut(listOf(vaultId)).handled)
        val fileName = dao.item(vaultId)!!.fileName
        rig.outHook = {
            if (it == MoveOutStep.FINISHED) throw kotlinx.coroutines.CancellationException("late")
        }

        rig.newMover().moveOut(vaultId)

        val rows = rig.rows()
        assertEquals(1, rows.size)
        assertEquals(0, rows.single().pending)
        assertEquals(
            MessageDigest.getInstance("SHA-256").digest(bytes).hex(),
            rig.sha256Of(rig.contentUri(rows.single().id)),
        )
        assertNotNull(mediaDao.get(rows.single().id))
        assertNull(dao.item(vaultId))
        assertFalse(rig.storage.itemFile(fileName).exists())
        assertTrue(rig.vaultFilesCreated().isEmpty())
    }

    @Test
    fun oldItemsDecryptAfterAProcessRestart() = runBlocking<Unit> {
        val bytes = jpeg()
        val (_, vaultId) = moveIn("${rig.prefix}70.jpg", bytes)
        val item = checkNotNull(dao.item(vaultId))

        val restarted = AndroidKeystoreVaultKeyProvider(context)
        restarted.requireExistingKeys()
        val cipher = VaultCipher(restarted)

        assertArrayEquals(
            bytes,
            cipher.openStream(rig.storage.itemFile(item.fileName), vaultId).use { it.readBytes() },
        )
        val thumb = cipher.decryptBytes(
            rig.storage.thumbFile(checkNotNull(item.thumbName)).readBytes(),
            vaultId,
            VaultCipher.Purpose.THUMBNAIL,
        )
        assertNotNull(BitmapFactory.decodeByteArray(thumb, 0, thumb.size))
        val meta = VaultMeta.fromJsonBytes(
            cipher.decryptBytes(item.metaBlob, vaultId, VaultCipher.Purpose.META),
        )
        assertEquals("${rig.prefix}70.jpg", meta.name)
    }
}
