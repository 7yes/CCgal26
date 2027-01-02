package com.syes.mgalery.data.vault

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.syes.mgalery.data.db.TagEntity
import com.syes.mgalery.data.db.VaultItemState
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.util.Random
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Plaintext-on-disk audit on the real stack (plan Task 16): a photo goes through the whole flow
 * (insert, index, private tag, move in, the original deleted as the consent would, secured) and is
 * read back through a [RoomVaultContentReader] with an open gate (thumbnail, full read with seeks,
 * details). Then EVERY file of the app sandbox (databases with `-wal` / `-shm`, shared_prefs, cache,
 * code_cache, files, no_backup) and the external app directories is scanned for the content
 * marker, the original file name, folder and metadata strings: none may be found.
 */
@RunWith(AndroidJUnit4::class)
class VaultPlaintextAuditRealTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val rig = RealStackRig(context, databaseName = "veil_audit_it.db")

    private val seed = System.nanoTime()
    private val marker = ByteArray(MARKER_SIZE).also { Random(seed).nextBytes(it) }
    private val originalName = "${rig.prefix}audit_name.jpg"
    private val originalFolder = "Pictures/VeilIt/"
    private val make = "MAKE_${rig.runId}"
    private val description = "DESC_${rig.runId}"

    @After
    fun cleanUp() = rig.cleanUp()

    /** A real JPEG with EXIF strings, then the marker twice as trailing bytes. */
    private fun photo(): ByteArray {
        val bitmap = Bitmap.createBitmap(PIXELS_W, PIXELS_H, Bitmap.Config.ARGB_8888)
        // Noise keeps the JPEG past several 4 KB cipher segments (about 30 KB).
        val noise = Random(seed)
        val pixels = IntArray(PIXELS_W * PIXELS_H) { noise.nextInt() or 0xFF000000.toInt() }
        bitmap.setPixels(pixels, 0, PIXELS_W, 0, 0, PIXELS_W, PIXELS_H)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
        bitmap.recycle()
        val file = File.createTempFile("veil_it_exif", ".jpg", context.cacheDir)
        try {
            file.writeBytes(out.toByteArray())
            ExifInterface(file).apply {
                setAttribute(ExifInterface.TAG_MAKE, make)
                setAttribute(ExifInterface.TAG_MODEL, "MODEL_${rig.runId}")
                setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, description)
                setAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, "200")
                saveAttributes()
            }
            return file.readBytes() + marker + marker
        } finally {
            file.delete()
        }
    }

    private class Needle(val label: String, val bytes: ByteArray) {
        // ISO-8859-1 maps every byte to one char, so a String search is an exact byte search.
        val text = String(bytes, Charsets.ISO_8859_1)
    }

    private fun needles(plain: ByteArray): List<Needle> = buildList {
        add(Needle("content marker", marker))
        for (text in listOf(
            originalName,
            originalFolder,
            make,
            "MODEL_${rig.runId}",
            description,
            rig.prefix,
        )) {
            add(Needle(text, text.toByteArray()))
            add(Needle("$text (UTF-16LE)", text.toByteArray(Charsets.UTF_16LE)))
        }
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(plain)
        add(Needle("sha256 raw", digest))
        add(Needle("sha256 hex", digest.joinToString("") { "%02x".format(it) }.toByteArray()))
    }

    private fun roots(): List<File> = listOfNotNull(
        context.dataDir,
        context.externalCacheDir,
        context.getExternalFilesDir(null),
    )

    /** Every file of the sandbox: "path: needle" for each needle found in it. */
    private fun scan(needles: List<Needle>): List<String> = roots()
        .flatMap { root -> root.walkTopDown().filter(File::isFile).toList() }
        .distinctBy { it.canonicalPath }
        .flatMap { file ->
            val text = try {
                String(file.readBytes(), Charsets.ISO_8859_1)
            } catch (_: java.io.IOException) {
                return@flatMap emptyList<String>()
            }
            needles.filter { text.contains(it.text) }.map { "${file.path}: ${it.label}" }
        }

    private fun SeekableByteChannel.readAt(position: Long, length: Int): ByteArray {
        position(position)
        val buf = ByteBuffer.allocate(length)
        while (buf.hasRemaining() && read(buf) >= 0) Unit
        return buf.array()
    }

    @Test
    fun noPlaintextOfTheFlowReachesTheSandbox() = runBlocking<Unit> {
        val bytes = photo()
        val wanted = needles(bytes)
        val dao = rig.db.vaultDao()
        val mediaDao = rig.db.mediaDao()

        // Insert as this app, index, tag private, move in.
        val uri = rig.insert(originalName, bytes)
        val id = android.content.ContentUris.parseId(uri)
        assertTrue(rig.syncer.index(MediaStore.getVolumeName(uri), listOf(id)))
        val priv = rig.db.tagDao().insert(TagEntity(name = "p_${rig.runId}", isPrivate = true))
        rig.db.tagDao().assign(listOf(id), listOf(priv))
        assertEquals(1, rig.repo.enqueueMoveIn(listOf(id)))
        val committed = rig.newMover().moveIn(id)
        assertTrue("$committed", committed is MoveInResult.Committed)
        val vaultId = (committed as MoveInResult.Committed).vaultId

        // The original is deleted through the resolver (the consent's effect) and secured.
        val original = checkNotNull(mediaDao.get(id))
        val request = checkNotNull(rig.originals.request())
        assertEquals(1, rig.resolver.delete(Uri.parse(original.uri), null, null))
        assertEquals(1, rig.originals.complete(request, granted = true))
        assertEquals(VaultItemState.SECURED, checkNotNull(dao.item(vaultId)).state)

        // MediaStore no longer lists the original, by its name.
        assertEquals(emptyList<RealStackRig.Row>(), rig.rows())

        // Read it back like Coil, Media3 and Details do.
        val reader = RoomVaultContentReader(
            VaultContentSource(dao, mediaDao, rig.storage, rig.cipher, rig.keys),
            object : VaultGate {
                override fun isOpen() = true
            },
        )
        val thumb = checkNotNull(reader.thumbnail(vaultId))
        assertNotNull(BitmapFactory.decodeByteArray(thumb, 0, thumb.size))
        reader.openItem(vaultId).use { channel ->
            assertEquals(bytes.size.toLong(), channel.size())
            assertArrayEquals(bytes, channel.readAt(0, bytes.size))
            assertArrayEquals(
                bytes.copyOfRange(4_090, 4_290),
                channel.readAt(4_090, 200),
            )
            assertArrayEquals(
                marker,
                channel.readAt(bytes.size - MARKER_SIZE.toLong(), MARKER_SIZE),
            )
        }
        val details = checkNotNull(reader.details(vaultId))
        assertEquals(originalName, details.name)
        assertEquals(originalFolder, details.relativePath)
        assertEquals(make, details.make)

        // The encrypted file is larger than the plaintext and has no 16-byte window of it.
        val item = checkNotNull(dao.item(vaultId))
        val cipherText = String(
            rig.storage.itemFile(item.fileName).readBytes(),
            Charsets.ISO_8859_1,
        )
        assertTrue(cipherText.length > bytes.size)
        for (offset in bytes.indices step WINDOW_STEP) {
            if (offset + WINDOW > bytes.size) break
            val window = String(bytes, offset, WINDOW, Charsets.ISO_8859_1)
            assertTrue("window at $offset is in the vault file", !cipherText.contains(window))
        }

        // Every file of the sandbox: first with the database open (its -wal / -shm exist) ...
        assertTrue(
            File(context.getDatabasePath("veil_audit_it.db").path + "-wal").exists() ||
                context.getDatabasePath("veil_audit_it.db").exists(),
        )
        assertEquals(emptyList<String>(), scan(wanted))
        // ... then closed.
        rig.db.close()
        assertEquals(emptyList<String>(), scan(wanted))
    }

    // Inside a transaction the query runs on the primary connection, the one that deletes rows
    // (the setting is per connection).
    private fun pragma(name: String): Int = rig.db.runInTransaction<Int> {
        rig.db.openHelper.writableDatabase.query("PRAGMA $name").use {
            it.moveToFirst()
            it.getInt(0)
        }
    }

    @Test
    fun secureDeleteIsOnForTheProductionBuiltDatabaseOnThePlatformSqlite() {
        assertEquals(1, pragma("secure_delete"))
    }

    /**
     * Luck-proof: the deleted rows share b-tree pages with hundreds of other rows, so the page stays
     * in use and only `secure_delete` wipes what was deleted. The main file is scanned after the
     * truncating checkpoint.
     */
    @Test
    fun deletedRowsAreWipedFromTheMainDatabaseFile() = runBlocking<Unit> {
        val secret = "SECRET_${rig.runId}_name"
        fun row(id: Long, name: String) = com.syes.mgalery.data.db.MediaEntity(
            id = id,
            volumeName = "external_primary",
            uri = "content://media/external_primary/images/media/$id",
            name = name,
            dateTaken = id,
            dateAdded = id,
            sortKey = id,
            size = 1_000,
            width = 10,
            height = 10,
            mimeType = "image/jpeg",
            bucketId = 1,
            bucketName = "Camera",
            relativePath = "DCIM/Camera/",
            orientation = 0,
            isTrashed = false,
            dateExpires = null,
            fingerprint = "1000:10x10",
        )
        val mediaDao = rig.db.mediaDao()
        mediaDao.upsert((1L..5L).map { row(it, "${secret}_$it.jpg") })
        mediaDao.upsert((100L..699L).map { row(it, "FILLER_${it}_${"x".repeat(60)}.jpg") })
        // Make sure the secrets reached the main file first (the case secure_delete exists for).
        assertTrue(rig.db.vaultDao().scrubWal())
        val dbFile = context.getDatabasePath("veil_audit_it.db")
        assertTrue(String(dbFile.readBytes(), Charsets.ISO_8859_1).contains(secret))

        rig.db.openHelper.writableDatabase.execSQL("DELETE FROM media WHERE id < 100")
        assertTrue(rig.db.vaultDao().scrubWal())

        val text = String(dbFile.readBytes(), Charsets.ISO_8859_1)
        assertTrue("deleted names left in the main file", !text.contains(secret))
        assertTrue("fillers must still be there", text.contains("FILLER_100_"))
    }

    private companion object {
        const val MARKER_SIZE = 64
        const val WINDOW = 16
        const val WINDOW_STEP = 64
        const val PIXELS_W = 128
        const val PIXELS_H = 96
    }
}
