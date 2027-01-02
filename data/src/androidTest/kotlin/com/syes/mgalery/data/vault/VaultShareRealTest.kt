package com.syes.mgalery.data.vault

import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.syes.mgalery.data.db.TagEntity
import com.syes.mgalery.data.db.VaultItemState
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.time.Clock
import java.util.Random
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The REAL share provider on the emulator (plan Task 19): a vault item goes through the whole real
 * flow (Keystore, filesystem, MediaStore, Room), is granted, and is then read through
 * `ContentResolver.openFileDescriptor` like a receiving app would, on a real
 * `StorageManager.openProxyFileDescriptor` descriptor: whole read, `fstat` size, seeks, write
 * modes refused, unknown token, a grant that outlives the gate, release of the channel, and no
 * decrypted byte on disk afterwards.
 */
@RunWith(AndroidJUnit4::class)
class VaultShareRealTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val rig = RealStackRig(context, databaseName = "veil_share_it.db")
    private val seed = System.nanoTime()
    private val marker = ByteArray(64).also { Random(seed).nextBytes(it) }
    private val originalName = "${rig.prefix}share_name.jpg"

    private var gateOpen = true
    private val store = ShareGrantStore()
    private lateinit var source: VaultContentSource
    private lateinit var grants: RoomVaultShareGrants
    private var opened = 0
    private var closed = 0
    private lateinit var plain: ByteArray
    private var vaultId = 0L

    @Before
    fun setUp() = runBlocking<Unit> {
        source = VaultContentSource(
            rig.db.vaultDao(),
            rig.db.mediaDao(),
            rig.storage,
            rig.cipher,
            rig.keys,
        )
        source.channelDecorator = { channel ->
            opened++
            object : SeekableByteChannel by channel {
                override fun close() {
                    closed++
                    channel.close()
                }
            }
        }
        grants = RoomVaultShareGrants({ gateOpen }, source, store)
        TestVaultShareProvider.testEndpoint = VaultShareEndpoint(
            TokenGatedVaultShareSource(store, source),
            StorageManagerProxyOpener(context),
        )
        plain = photo()
        vaultId = secure(plain)
    }

    @After
    fun tearDown() {
        TestVaultShareProvider.testEndpoint = null
        rig.cleanUp()
    }

    /** A real JPEG bigger than several cipher segments, ending in the marker twice. */
    private fun photo(): ByteArray {
        val w = 128
        val h = 96
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val noise = Random(seed)
        bitmap.setPixels(
            IntArray(w * h) { noise.nextInt() or 0xFF000000.toInt() },
            0,
            w,
            0,
            0,
            w,
            h,
        )
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
        bitmap.recycle()
        val file = File.createTempFile("veil_it_share", ".jpg", context.cacheDir)
        try {
            file.writeBytes(out.toByteArray())
            ExifInterface(file).apply {
                setAttribute(ExifInterface.TAG_MAKE, "MAKE_${rig.runId}")
                saveAttributes()
            }
            return file.readBytes() + marker + marker
        } finally {
            file.delete()
        }
    }

    /** The real flow of the audit test: insert, index, private tag, move in, original deleted. */
    private suspend fun secure(bytes: ByteArray): Long {
        val uri = rig.insert(originalName, bytes)
        val id = android.content.ContentUris.parseId(uri)
        assertTrue(rig.syncer.index(MediaStore.getVolumeName(uri), listOf(id)))
        val priv = rig.db.tagDao().insert(TagEntity(name = "p_${rig.runId}", isPrivate = true))
        rig.db.tagDao().assign(listOf(id), listOf(priv))
        assertEquals(1, rig.repo.enqueueMoveIn(listOf(id)))
        val committed = rig.newMover().moveIn(id)
        assertTrue("$committed", committed is MoveInResult.Committed)
        val vaultId = (committed as MoveInResult.Committed).vaultId
        val original = checkNotNull(rig.db.mediaDao().get(id))
        val request = checkNotNull(rig.originals.request())
        assertEquals(1, rig.resolver.delete(Uri.parse(original.uri), null, null))
        assertEquals(1, rig.originals.complete(request, granted = true))
        assertEquals(VaultItemState.SECURED, checkNotNull(rig.db.vaultDao().item(vaultId)).state)
        return vaultId
    }

    /** The granted uri moved to the test authority the manifest registers. */
    private fun grantUri(): Uri {
        val granted = runBlocking { grants.grant(listOf(vaultId)) } as VaultShareResult.Granted
        val real = Uri.parse(granted.items.single().uri)
        return Uri.parse(
            VaultShareUris.build(real.pathSegments[0], real.pathSegments[1], TEST_AUTHORITY),
        )
    }

    private fun open(uri: Uri): ParcelFileDescriptor =
        checkNotNull(context.contentResolver.openFileDescriptor(uri, "r"))

    private fun FileInputStream.readAt(position: Long, length: Int): ByteArray {
        channel.position(position)
        val buffer = ByteBuffer.allocate(length)
        while (buffer.hasRemaining() && channel.read(buffer) >= 0) Unit
        return buffer.array().copyOf(buffer.position())
    }

    private fun awaitReleased() {
        val deadline = System.currentTimeMillis() + 10_000
        while (closed < opened && System.currentTimeMillis() < deadline) Thread.sleep(50)
    }

    @Test
    fun aReceivingAppReadsTheWholePlaintextThroughTheRealProviderAndSeeks() {
        val uri = grantUri()

        val pfd = open(uri)
        // fstat of a proxy descriptor reports the size from onGetSize.
        assertEquals(plain.size.toLong(), pfd.statSize)
        assertEquals(plain.size.toLong(), Os.fstat(pfd.fileDescriptor).st_size)
        // The stream owns the descriptor: closing it closes both (no double close).
        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
            assertArrayEquals(plain, input.readAt(0, plain.size))
            // Random offsets, across 4 KB segment boundaries, backwards and at the end.
            assertArrayEquals(plain.copyOfRange(4_090, 4_290), input.readAt(4_090, 200))
            assertArrayEquals(plain.copyOfRange(8_191, 8_193), input.readAt(8_191, 2))
            assertArrayEquals(plain.copyOfRange(100, 228), input.readAt(100, 128))
            assertArrayEquals(
                plain.copyOfRange(plain.size - 64, plain.size),
                input.readAt(plain.size - 64L, 64),
            )
            assertEquals(0, input.readAt(plain.size.toLong(), 16).size)
            // lseek itself (what a video uploader does).
            assertEquals(1_234L, Os.lseek(pfd.fileDescriptor, 1_234, OsConstants.SEEK_SET))
            assertEquals(
                plain.size.toLong(),
                Os.lseek(pfd.fileDescriptor, 0, OsConstants.SEEK_END),
            )
        }
    }

    @Test
    fun queryAnswersTheRealNameAndSizeAndTypeTheMimeType() {
        val uri = grantUri()

        val cursor = checkNotNull(context.contentResolver.query(uri, null, null, null, null))
        cursor.use {
            assertTrue(it.moveToFirst())
            assertEquals(
                originalName,
                it.getString(it.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)),
            )
            assertEquals(
                plain.size.toLong(),
                it.getLong(it.getColumnIndexOrThrow(OpenableColumns.SIZE)),
            )
        }
        assertEquals("image/jpeg", context.contentResolver.getType(uri))
    }

    @Test
    fun writeModesAreRefusedAndNothingIsOpened() {
        val uri = grantUri()

        for (mode in listOf("w", "rw", "rwt", "wt", "wa")) {
            assertThrows(mode, FileNotFoundException::class.java) {
                context.contentResolver.openFileDescriptor(uri, mode)
            }
        }
        assertEquals(0, opened)
    }

    @Test
    fun anUnknownTokenIsNotFoundAndReadsNothing() {
        val unknown = Uri.parse(
            VaultShareUris.build("AAAAAAAAAAAAAAAAAAAAAA", "x.jpg", TEST_AUTHORITY),
        )

        assertThrows(FileNotFoundException::class.java) { open(unknown) }
        assertNull(context.contentResolver.getType(unknown))
        assertEquals(0, opened)
    }

    @Test
    fun aGrantOutlivesTheGateButNoGrantMeansNoRead() {
        val uri = grantUri()
        gateOpen = false

        ParcelFileDescriptor.AutoCloseInputStream(open(uri)).use {
            assertArrayEquals(plain, it.readAt(0, plain.size))
        }
        // With the gate closed nothing new is granted.
        assertEquals(VaultShareResult.Locked, runBlocking { grants.grant(listOf(vaultId)) })
    }

    @Test
    fun closingTheDescriptorReleasesTheDecryptingChannel() {
        val uri = grantUri()

        ParcelFileDescriptor.AutoCloseInputStream(open(uri)).use {
            it.readAt(0, 16)
            assertTrue(opened >= 1)
        }
        awaitReleased()

        assertEquals("every opened channel is closed", opened, closed)
    }

    @Test
    fun readingThroughTheProviderWritesNoPlaintextToTheSandbox() {
        val uri = grantUri()
        ParcelFileDescriptor.AutoCloseInputStream(open(uri)).use { it.readAt(0, plain.size) }
        context.contentResolver.query(uri, null, null, null, null)?.close()
        awaitReleased()

        val needles = listOf(
            "content marker" to String(marker, Charsets.ISO_8859_1),
            "name" to originalName,
            "name UTF-16" to
                String(originalName.toByteArray(Charsets.UTF_16LE), Charsets.ISO_8859_1),
            "make" to "MAKE_${rig.runId}",
        )
        val roots = listOfNotNull(
            context.dataDir,
            context.externalCacheDir,
            context.getExternalFilesDir(null),
        )
        for (database in listOf(true, false)) {
            if (!database) rig.db.close()
            val hits = roots.flatMap { it.walkTopDown().filter(File::isFile).toList() }
                .distinctBy { it.canonicalPath }
                .flatMap { file ->
                    val text = try {
                        String(file.readBytes(), Charsets.ISO_8859_1)
                    } catch (_: java.io.IOException) {
                        return@flatMap emptyList<String>()
                    }
                    needles.filter { text.contains(it.second) }.map { "${file.path}: ${it.first}" }
                }
            // The real name is legitimately in the encrypted blob only; the marker never is.
            assertEquals("database open=$database", emptyList<String>(), hits)
        }
    }

    private companion object {
        const val TEST_AUTHORITY = "com.syes.mgalery.data.test.vaultshare"
    }
}
