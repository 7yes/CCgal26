package com.syes.mgalery.data.vault

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.syes.mgalery.data.db.MEDIA_TYPE_VIDEO
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.testing.mediaEntity
import com.syes.mgalery.data.testing.mediaRow
import com.syes.mgalery.domain.model.MediaDetails
import com.syes.mgalery.domain.model.MediaType
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.util.Random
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

/**
 * Plaintext-on-disk audit (plan Task 16): a real move-in of a photo and a video whose content,
 * name, folder and metadata carry unique markers, real reads through [RoomVaultContentReader],
 * then a byte scan of the whole temp / app tree (vault files, tmp, caches, the Room `.db`, `-wal`
 * and `-shm`) for every one of them.
 */
@RunWith(RobolectricTestRunner::class)
class VaultPlaintextAuditTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: VeilDatabase
    private lateinit var h: MoverHarness
    private lateinit var reader: RoomVaultContentReader

    private val token = "VAUDIT7f3c91ab"
    private val marker = ByteArray(MARKER_SIZE).also { Random(4242).nextBytes(it) }
    private val photoName = "IMG_${token}_beach.jpg"
    private val photoPath = "DCIM/${token}_Holiday/"
    private val videoName = "VID_${token}_party.mp4"
    private val videoPath = "Movies/${token}_Party/"

    private val photoDetails = MediaDetails(
        name = photoName,
        relativePath = photoPath,
        size = 1,
        width = 4_000,
        height = 3_000,
        mimeType = "image/jpeg",
        takenAt = 1,
        make = "MAKE_$token",
        model = "MODEL_$token",
        iso = 200,
        aperture = 1.8,
        exposureSeconds = 0.01,
        focalLengthMm = 26.0,
        location = com.syes.mgalery.domain.model.GeoPoint(37.5, -122.25),
    )
    private val videoDetails = photoDetails.copy(
        name = videoName,
        relativePath = videoPath,
        mimeType = "video/mp4",
        make = null,
        model = null,
        type = MediaType.Video,
        durationMs = 5_000,
        videoCodec = "video/CODEC_$token",
    )

    @Before
    fun setUp() {
        // The production builder: what is proven here is what ships.
        db = VeilDatabase.builder(context, "audit.db").allowMainThreadQueries().build()
        h = MoverHarness(tmp.root, db)
        addFillers()
        reader = RoomVaultContentReader(
            VaultContentSource(h.dao, h.mediaDao, h.storage, h.cipher, h.keys),
            object : VaultGate {
                override fun isOpen() = true
            },
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    /**
     * Hundreds of other rows, in the index AND in the fake MediaStore (a sync keeps them): the
     * audited rows (ids 1-5) share their b-tree pages with them, so deleting those rows leaves the
     * page in use and only `secure_delete` wipes the deleted bytes. With a one-page table the
     * whole page is freed and an audit passes by luck.
     */
    private fun addFillers() = runBlocking {
        val fillerName = "x".repeat(FILLER_NAME_PAD)
        val entities = (FILLER_FIRST..FILLER_LAST).map {
            mediaEntity(it).copy(name = "FILLER_${it}_$fillerName.jpg")
        }
        h.mediaDao.upsert(entities)
        h.source.add(*(FILLER_FIRST..FILLER_LAST).map { mediaRow(it) }.toTypedArray())
    }

    /** Random bytes with the marker at the start, across a 4 KB segment boundary and at the very end. */
    private fun plaintext(size: Int, seed: Long): ByteArray {
        val data = randomBytes(size, seed)
        marker.copyInto(data, 0)
        marker.copyInto(data, 4_096 - 10)
        marker.copyInto(data, data.size / 2)
        marker.copyInto(data, data.size - MARKER_SIZE)
        return data
    }

    private suspend fun original(
        id: Long,
        bytes: ByteArray,
        name: String,
        path: String,
        video: Boolean,
    ) {
        val row = if (video) {
            h.givenOriginal(id, bytes, MEDIA_TYPE_VIDEO, "video/mp4", durationMs = 5_000)
        } else {
            h.givenOriginal(id, bytes)
        }
        h.mediaDao.upsert(listOf(row.copy(name = name, relativePath = path)))
        h.details.result = if (video) videoDetails else photoDetails
    }

    private fun SeekableByteChannel.readAt(position: Long, length: Int): ByteArray {
        position(position)
        val buf = ByteBuffer.allocate(length)
        while (buf.hasRemaining() && read(buf) >= 0) Unit
        return buf.array()
    }

    /** thumbnail, a full read, seeks (incl. the tail) and details: what Coil, Media3 and Details do. */
    private suspend fun view(vaultId: Long, plain: ByteArray, expectedName: String) {
        assertNotNull(reader.thumbnail(vaultId))
        reader.openItem(vaultId).use { channel ->
            assertEquals(plain.size.toLong(), channel.size())
            assertArrayEquals(plain, channel.readAt(0, plain.size))
            assertArrayEquals(
                plain.copyOfRange(4_000, 4_200),
                channel.readAt(4_000, 200),
            )
            assertArrayEquals(
                marker,
                channel.readAt(plain.size - MARKER_SIZE.toLong(), MARKER_SIZE),
            )
        }
        assertEquals(expectedName, checkNotNull(reader.details(vaultId)).name)
    }

    private class Needle(val label: String, val bytes: ByteArray) {
        // ISO-8859-1 maps every byte to one char, so String search is an exact byte search.
        val text = String(bytes, Charsets.ISO_8859_1)
    }

    /** The content marker and the plaintext hashes: never in any file, in any state. */
    private fun contentNeedles(plainSha: List<ByteArray>): List<Needle> = buildList {
        add(Needle("marker", marker))
        for (sha in plainSha) {
            add(Needle("sha256 raw", sha))
            add(Needle("sha256 hex", hex(sha).toByteArray()))
        }
    }

    /** Real names, folders and metadata strings: they live in the index while an original does. */
    private fun nameNeedles(): List<Needle> = buildList {
        for (text in listOf(
            photoName,
            photoPath,
            videoName,
            videoPath,
            "MAKE_$token",
            "MODEL_$token",
            "CODEC_$token",
            token,
        )) {
            add(Needle(text, text.toByteArray()))
            add(Needle("$text (UTF-16LE)", text.toByteArray(Charsets.UTF_16LE)))
        }
    }

    private fun needles(plainSha: List<ByteArray>) = contentNeedles(plainSha) + nameNeedles()

    /** [wanted] in no file at all, with the database open and then closed. */
    private fun assertCleanOpenAndClosed(wanted: List<Needle>) {
        assertTrue(allFiles().any { isDatabaseFile(it) })
        assertEquals(emptyList<String>(), scan(wanted))
        db.close()
        assertEquals(emptyList<String>(), scan(wanted))
    }

    private fun roots(): List<File> = listOfNotNull(
        tmp.root,
        context.dataDir,
        context.cacheDir,
        context.filesDir,
        context.noBackupFilesDir,
        context.externalCacheDir,
        context.getExternalFilesDir(null),
        context.getDatabasePath("audit.db").parentFile,
    )

    private fun allFiles(): List<File> = roots().flatMap { it.walkTopDown().filter(File::isFile) }
        .distinctBy { it.canonicalPath }

    private fun isDatabaseFile(file: File) = file.name.startsWith("audit.db")

    /** "file: needle" for every needle found in any file (the files filtered by [include]). */
    private fun scan(needles: List<Needle>, include: (File) -> Boolean = { true }): List<String> =
        allFiles().filter(include).flatMap { file ->
            val text = String(file.readBytes(), Charsets.ISO_8859_1)
            needles.filter { text.contains(it.text) }.map { "${file.name}: ${it.label}" }
        }

    @Test
    fun `no plaintext of a photo or a video reaches any file`() = runTest {
        val photo = plaintext(30_000, 1)
        val video = plaintext(70_000, 2)
        val wanted = needles(listOf(sha(photo), sha(video)))

        original(1, photo, photoName, photoPath, video = false)
        val photoId = h.enqueue(1).vaultId
        assertTrue(h.mover.moveIn(1) is MoveInResult.Committed)
        original(2, video, videoName, videoPath, video = true)
        val videoId = h.enqueue(2).vaultId
        assertTrue(h.mover.moveIn(2) is MoveInResult.Committed)

        view(photoId, photo, photoName)
        view(videoId, video, videoName)
        // ENCRYPTED: the original's index row (real name and folder) still lives in Room by design,
        // so the database files are excluded until the original is gone.
        assertEquals(emptyList<String>(), scan(wanted) { !isDatabaseFile(it) })

        // The originals are gone from MediaStore (the fake source is empty): both become SECURED.
        assertEquals(2, h.originals.secureVanishedOriginals())
        view(photoId, photo, photoName)
        view(videoId, video, videoName)

        // SECURED, database still open (the -wal / -shm files exist): the deleted index rows'
        // pages must not linger in the write-ahead log either.
        assertCleanOpenAndClosed(wanted)
    }

    @Test
    fun `the sync dropping an ENCRYPTED original by itself leaves no name behind`() = runTest {
        val photo = plaintext(30_000, 1)
        val wanted = needles(listOf(sha(photo)))
        original(1, photo, photoName, photoPath, video = false)
        h.enqueue(1)
        assertTrue(h.mover.moveIn(1) is MoveInResult.Committed)
        assertTrue(checkNotNull(h.mediaDao.get(1)).name == photoName)

        // The original is deleted by another app: the sync (not secureVanishedOriginals) drops its row.
        h.syncer.sync()

        assertEquals(null, h.mediaDao.get(1))
        assertCleanOpenAndClosed(wanted)
    }

    @Test
    fun `a failed move-in leaves no plaintext or ciphertext file and no content in the database`() =
        runTest {
            val photo = plaintext(30_000, 1)
            val content = contentNeedles(listOf(sha(photo)))
            original(1, photo, photoName, photoPath, video = false)
            h.enqueue(1)
            // The copy is corrupted before VERIFYING: the move fails and its tmp files go.
            h.thumbnails.onMake = { h.corruptBiggestTmpFile() }

            assertTrue(h.mover.moveIn(1) is MoveInResult.Failed)

            assertTrue(h.noFiles())
            // The original keeps its index row (real name by design): only content must be absent.
            assertCleanOpenAndClosed(content)
        }

    @Test
    fun `cancelling an ENCRYPTED item leaves no vault file and no content`() = runTest {
        val photo = plaintext(30_000, 1)
        val content = contentNeedles(listOf(sha(photo)))
        original(1, photo, photoName, photoPath, video = false)
        val vaultId = h.enqueue(1).vaultId
        assertTrue(h.mover.moveIn(1) is MoveInResult.Committed)
        // The user refused the deletion: the original is still in MediaStore, unchanged.
        h.source.add(mediaRow(1, size = photo.size.toLong()))

        val outcome = RoomVaultRepository(h.dao, h.storage, FakeVaultMoveScheduler(), h.originals)
            .enqueueMoveOut(listOf(vaultId))

        assertEquals(1, outcome.handled)
        assertEquals(null, h.dao.item(vaultId))
        assertTrue(h.noFiles())
        assertCleanOpenAndClosed(content)
    }

    @Test
    fun `a full restore leaves no vault file and no content`() = runTest {
        val photo = plaintext(30_000, 1)
        val content = contentNeedles(listOf(sha(photo)))
        original(1, photo, photoName, photoPath, video = false)
        val vaultId = h.enqueue(1).vaultId
        assertTrue(h.mover.moveIn(1) is MoveInResult.Committed)
        assertEquals(1, h.originals.secureVanishedOriginals())

        val outcome = RoomVaultRepository(h.dao, h.storage, FakeVaultMoveScheduler(), h.originals)
            .enqueueMoveOut(listOf(vaultId))
        assertEquals(1, outcome.handled)
        val restored = h.mover.moveOut(vaultId)
        assertTrue("$restored", restored is MoveOutResult.Restored)

        assertEquals(null, h.dao.item(vaultId))
        assertTrue(h.noFiles())
        // The restored file is public again, so its name is back in the index by design.
        assertCleanOpenAndClosed(content)
    }

    @Test
    fun `deleted index rows are wiped from the main database file`() = runTest {
        // Rows 1-5 share their b-tree page with the fillers: the page stays in use after the delete.
        val secret = "SECRET_${token}_name"
        h.mediaDao.upsert((1L..5L).map { mediaEntity(it).copy(name = "${secret}_$it.jpg") })
        // The secrets must reach the main file first: only then can a delete leave them behind.
        assertTrue(db.vaultDao().scrubWal())
        val mainFile = context.getDatabasePath("audit.db")
        assertTrue(String(mainFile.readBytes(), Charsets.ISO_8859_1).contains(secret))
        db.openHelper.writableDatabase.execSQL("DELETE FROM media WHERE id < $FILLER_FIRST")
        assertEquals(null, h.mediaDao.get(3))
        db.close()

        val hits = scan(listOf(Needle(secret, secret.toByteArray())))
        assertEquals(emptyList<String>(), hits)
    }

    @Test
    fun `the vault files are larger than the plaintext and share no 16 byte window with it`() =
        runTest {
            val photo = plaintext(30_000, 1)
            h.details.result = photoDetails
            val id = h.givenSecured(1, photo)
            val item = checkNotNull(h.dao.item(id))
            val cipherText = String(
                h.storage.itemFile(item.fileName).readBytes(),
                Charsets.ISO_8859_1,
            )

            assertTrue(cipherText.length > photo.size)
            for (offset in photo.indices step 16) {
                if (offset + WINDOW > photo.size) break
                val window = String(photo, offset, WINDOW, Charsets.ISO_8859_1)
                assertTrue("window at $offset is in the ciphertext", !cipherText.contains(window))
            }
        }

    @Test
    fun `the scanner finds plaintext in a file and in the database bytes`() = runTest {
        val wanted = needles(emptyList())
        File(context.cacheDir, "leak.bin").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3) + marker + photoName.toByteArray())
        }
        val hits = scan(wanted)
        assertTrue(hits.toString(), hits.any { it == "leak.bin: marker" })
        assertTrue(hits.toString(), hits.any { it == "leak.bin: $photoName" })
    }

    @Test
    fun `the vault row and vault_item keep exactly the reviewed plaintext columns`() = runTest {
        h.details.result = photoDetails
        val id = h.givenSecured(1, plaintext(10_000, 3))
        val sqlite = db.openHelper.readableDatabase

        // A new TEXT or BLOB column must be reviewed against the metadata design (D1): update the
        // expected set only after deciding the value is safe in plaintext.
        assertEquals(
            setOf(
                "volumeName",
                "uri",
                "name",
                "mimeType",
                "bucketName",
                "relativePath",
                "fingerprint",
            ),
            textColumns(sqlite, "media"),
        )
        assertEquals(
            setOf(
                "state",
                "originalUri",
                "originalVolume",
                "originalFingerprint",
                "fileName",
                "thumbName",
                "metaBlob",
                "lastError",
                "restoreUri",
            ),
            textColumns(sqlite, "vault_item"),
        )
        assertEquals(
            setOf("state", "fileName", "thumbName", "tmpNames", "lastError"),
            textColumns(sqlite, "vault_job"),
        )

        // What the vault row actually holds in those columns.
        val row = checkNotNull(h.mediaDao.get(id))
        assertEquals("vault", row.volumeName)
        assertEquals("veil-vault://items/$id", row.uri)
        assertEquals(PLACEHOLDER_PHOTO_NAME, row.name)
        assertNull(row.relativePath)
        assertEquals("image/jpeg", row.mimeType)
        assertEquals("Camera", row.bucketName)
        assertEquals("10000:4000x3000", row.fingerprint)
        val item = checkNotNull(h.dao.item(id))
        assertNull(item.originalUri)
        assertNull(item.originalVolume)
        assertNull(item.originalFingerprint)
        assertNull(item.restoreUri)
        assertNull(item.lastError)
        assertTrue(item.fileName.matches(Regex("[0-9a-f]{32}")))
        assertTrue(checkNotNull(item.thumbName).matches(Regex("[0-9a-f]{32}")))
    }

    private fun textColumns(sqlite: SupportSQLiteDatabase, table: String): Set<String> =
        sqlite.query("PRAGMA table_info($table)").use { cursor ->
            val result = mutableSetOf<String>()
            val name = cursor.getColumnIndexOrThrow("name")
            val type = cursor.getColumnIndexOrThrow("type")
            while (cursor.moveToNext()) {
                if (cursor.getString(type).uppercase() in setOf("TEXT", "BLOB")) {
                    result += cursor.getString(name)
                }
            }
            result
        }

    private companion object {
        const val MARKER_SIZE = 64
        const val WINDOW = 16
        const val FILLER_FIRST = 100L
        const val FILLER_LAST = 699L
        const val FILLER_NAME_PAD = 60
    }
}
