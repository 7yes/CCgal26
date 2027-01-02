package com.syes.mgalery.data.vault

import androidx.test.core.app.ApplicationProvider
import com.syes.mgalery.data.db.MEDIA_TYPE_VIDEO
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.domain.model.GeoPoint
import com.syes.mgalery.domain.model.MediaType
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private class FakeGate(var open: Boolean = true) : VaultGate {
    override fun isOpen() = open
}

@RunWith(RobolectricTestRunner::class)
class VaultContentReaderTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var db: VeilDatabase
    private lateinit var h: MoverHarness
    private val gate = FakeGate()
    private lateinit var reader: RoomVaultContentReader

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        h = MoverHarness(tmp.root, db)
        reader = RoomVaultContentReader(
            VaultContentSource(h.dao, h.mediaDao, h.storage, h.cipher, h.keys),
            gate,
        )
    }

    @After
    fun tearDown() = db.close()

    private fun SeekableByteChannel.readFully(): ByteArray {
        val out = ByteArray(size().toInt())
        val buf = ByteBuffer.wrap(out)
        while (buf.hasRemaining() && read(buf) >= 0) Unit
        return out
    }

    private suspend fun fileNameOf(vaultId: Long) = checkNotNull(h.dao.item(vaultId)).fileName

    private fun snapshot(): Map<String, Long> {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val roots = listOf(tmp.root, context.cacheDir, context.filesDir, context.noBackupFilesDir)
        return roots.flatMap { it.walkTopDown().filter(File::isFile).toList() }
            .associate { it.path to it.length() * 31 + it.lastModified() }
    }

    // --- content

    @Test
    fun `thumbnail item and details return the plaintext of the original`() = runTest {
        val bytes = randomBytes(10_000, 1)
        h.details.result = h.sampleDetails()
        val id = h.givenSecured(1, bytes)

        assertArrayEquals(h.thumbnails.result, reader.thumbnail(id))
        reader.openItem(id).use { channel ->
            assertEquals(bytes.size.toLong(), channel.size())
            assertArrayEquals(bytes, channel.readFully())
        }
        val details = checkNotNull(reader.details(id))
        assertFalse(details.name.startsWith("Private "))
        assertEquals("DCIM/Camera/", details.relativePath)
        assertEquals(bytes.size.toLong(), details.size)
        assertEquals(4_000, details.width)
        assertEquals(3_000, details.height)
        assertEquals("image/jpeg", details.mimeType)
        assertEquals("Acme", details.make)
        assertEquals("Cam 1", details.model)
        assertEquals(200, details.iso)
        assertEquals(GeoPoint(37.5, -122.25), details.location)
        assertEquals(MediaType.Image, details.type)
    }

    @Test
    fun `a video maps to video details`() = runTest {
        h.details.result = h.sampleDetails()
        val id = h.givenSecured(
            2,
            randomBytes(9_000, 2),
            mediaType = MEDIA_TYPE_VIDEO,
            mimeType = "video/mp4",
        )
        assertEquals(MediaType.Video, checkNotNull(reader.details(id)).type)
    }

    @Test
    fun `the channel seeks`() = runTest {
        val bytes = randomBytes(20_000, 3)
        val id = h.givenSecured(3, bytes)
        reader.openItem(id).use { channel ->
            channel.position(5_000)
            val buf = ByteBuffer.allocate(100)
            while (buf.hasRemaining() && channel.read(buf) >= 0) Unit
            assertArrayEquals(bytes.copyOfRange(5_000, 5_100), buf.array())
        }
    }

    @Test
    fun `an item without a thumbnail answers null`() = runTest {
        h.thumbnails.result = null
        val id = h.givenSecured(4)
        assertNull(reader.thumbnail(id))
    }

    @Test
    fun `an ENCRYPTED item is readable`() = runTest {
        val bytes = randomBytes(5_000, 5)
        h.givenOriginal(5, bytes)
        val id = h.enqueue(5).vaultId
        check(h.mover.moveIn(5) is MoveInResult.Committed)
        reader.openItem(id).use { assertArrayEquals(bytes, it.readFully()) }
        assertNotNull(reader.thumbnail(id))
    }

    @Test
    fun `a RESTORING item is readable`() = runTest {
        val bytes = randomBytes(5_000, 6)
        val id = h.givenSecured(6, bytes)
        h.dao.beginRestore(id)
        reader.openItem(id).use { assertArrayEquals(bytes, it.readFully()) }
        assertNotNull(reader.details(id))
    }

    // --- gate

    @Test
    fun `a closed gate fails every method and reads nothing`() = runTest {
        val id = h.givenSecured(7)
        gate.open = false
        val streaming = h.keys.streamingCalls
        val required = h.keys.requireCalls
        val before = snapshot()

        assertThrows(VaultLockedException::class.java) { runSuspend { reader.thumbnail(id) } }
        assertThrows(VaultLockedException::class.java) { runSuspend { reader.openItem(id) } }
        assertThrows(VaultLockedException::class.java) { runSuspend { reader.details(id) } }

        assertEquals(streaming, h.keys.streamingCalls)
        assertEquals(required, h.keys.requireCalls)
        assertEquals(before, snapshot())
    }

    @Test
    fun `a channel opened before the gate closed keeps working, a new open fails`() = runTest {
        val bytes = randomBytes(12_000, 8)
        val id = h.givenSecured(8, bytes)
        reader.openItem(id).use { channel ->
            gate.open = false
            assertArrayEquals(bytes, channel.readFully())
            assertThrows(VaultLockedException::class.java) { runSuspend { reader.openItem(id) } }
        }
        gate.open = true
        reader.openItem(id).close()
    }

    // --- keys and missing

    @Test
    fun `missing keys fail without creating keys`() = runTest {
        val id = h.givenSecured(9)
        h.keys.keysExist = false
        assertThrows(VaultKeyException::class.java) { runSuspend { reader.openItem(id) } }
        assertThrows(VaultKeyException::class.java) { runSuspend { reader.thumbnail(id) } }
        assertThrows(VaultKeyException::class.java) { runSuspend { reader.details(id) } }
        assertFalse(h.keys.keysExist)
    }

    @Test
    fun `an unknown id is missing`() = runTest {
        assertThrows(VaultItemMissingException::class.java) { runSuspend { reader.openItem(-99) } }
        assertThrows(VaultItemMissingException::class.java) { runSuspend { reader.thumbnail(-99) } }
        assertNull(reader.details(-99))
    }

    @Test
    fun `a deleted file is missing`() = runTest {
        val id = h.givenSecured(10)
        h.storage.itemFile(fileNameOf(id)).delete()
        assertThrows(VaultItemMissingException::class.java) { runSuspend { reader.openItem(id) } }
    }

    @Test
    fun `a tampered item file is corrupt and keeps its cause`() = runTest {
        val id = h.givenSecured(11)
        val file = h.storage.itemFile(fileNameOf(id))
        val data = file.readBytes()
        data[60] = (data[60].toInt() xor 0x55).toByte()
        file.writeBytes(data)
        val e = assertThrows(VaultCorruptException::class.java) {
            runSuspend { reader.openItem(id) }
        }
        assertNotNull(e.cause)
        assertTrue(e.message!!.contains("$id"))
    }

    @Test
    fun `a tampered thumbnail is corrupt`() = runTest {
        val id = h.givenSecured(12)
        val name = checkNotNull(h.dao.item(id)?.thumbName)
        val file = h.storage.thumbFile(name)
        val data = file.readBytes()
        data[data.size - 1] = (data.last().toInt() xor 0x55).toByte()
        file.writeBytes(data)
        val e = assertThrows(VaultCorruptException::class.java) {
            runSuspend { reader.thumbnail(id) }
        }
        assertNotNull(e.cause)
    }

    // --- concurrency and no writes

    @Test
    fun `concurrent reads all return the right bytes`() = runTest {
        val items = (20L..27L).associate { it to randomBytes(9_000 + it.toInt(), it) }
        val ids = items.mapValues { (original, bytes) -> h.givenSecured(original, bytes) }
        val results = withContext(Dispatchers.Default) {
            (0 until 40).map { n ->
                val original = 20L + n % 8
                async {
                    reader.openItem(ids.getValue(original)).use { it.readFully() } to
                        items.getValue(original)
                }
            }.awaitAll()
        }
        results.forEach { (got, want) -> assertArrayEquals(want, got) }
    }

    @Test
    fun `reading writes no file anywhere`() = runTest {
        val bytes = randomBytes(30_000, 13)
        h.details.result = h.sampleDetails()
        val id = h.givenSecured(13, bytes)
        val before = snapshot()

        reader.thumbnail(id)
        reader.openItem(id).use { it.readFully() }
        reader.details(id)

        assertEquals(before, snapshot())
    }

    private fun <T> runSuspend(block: suspend () -> T): T =
        kotlinx.coroutines.runBlocking { block() }
}
