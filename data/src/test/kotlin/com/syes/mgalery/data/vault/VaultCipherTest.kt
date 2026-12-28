package com.syes.mgalery.data.vault

import com.syes.mgalery.data.vault.VaultCipher.Purpose
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.security.MessageDigest
import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VaultCipherTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val cipher = VaultCipher(InMemoryVaultKeyProvider())
    private val id = 42L

    private fun bytes(size: Int, seed: Long = 7): ByteArray =
        ByteArray(size).also { Random(seed).nextBytes(it) }

    private fun sha(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    private fun seal(
        plain: ByteArray,
        purpose: Purpose = Purpose.ITEM,
    ): Pair<File, VaultCipher.Sealed> {
        val file = tmp.newFile()
        val sealed = cipher.encrypt(ByteArrayInputStream(plain), file, id, purpose)
        return file to sealed
    }

    private fun readAll(channel: SeekableByteChannel): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteBuffer.allocate(3000)
        while (true) {
            buf.clear()
            if (channel.read(buf) < 0) break
            out.write(buf.array(), 0, buf.position())
        }
        return out.toByteArray()
    }

    private fun readFully(channel: SeekableByteChannel, count: Int): ByteArray {
        val buf = ByteBuffer.allocate(count)
        while (buf.hasRemaining()) {
            if (channel.read(buf) < 0) break
        }
        return buf.array().copyOf(buf.position())
    }

    // 1. Round trip and no plaintext on disk

    @Test
    fun roundTripSizesMatchIndependentHashAndStreamDecrypts() {
        for (size in listOf(0, 1, 4095, 4096, 4097)) {
            val plain = bytes(size)
            val (file, sealed) = seal(plain)
            assertEquals(size.toLong(), sealed.plainSize)
            assertArrayEquals(sha(plain), sealed.sha256)
            assertTrue(file.length() > size)
            cipher.openStream(file, id).use { assertArrayEquals(plain, it.readBytes()) }
        }
    }

    @Test
    fun largeRoundTrip() {
        val plain = bytes(20 * 1024 * 1024)
        val (file, sealed) = seal(plain)
        assertEquals(plain.size.toLong(), sealed.plainSize)
        assertArrayEquals(sha(plain), sealed.sha256)
        cipher.openStream(file, id).use { assertArrayEquals(plain, it.readBytes()) }
        assertTrue(cipher.verify(file, id, sealed))
    }

    @Test
    fun encryptedFileHasNoPlaintextOnDisk() {
        val plain = ByteArray(20_000) { 0x5A }
        val (file, _) = seal(plain)
        val onDisk = file.readBytes()
        assertTrue(onDisk.size > plain.size)
        assertFalse(onDisk.contentEquals(plain))
        val marker = ByteArray(64) { 0x5A }
        var found = false
        for (i in 0..onDisk.size - marker.size) {
            if (onDisk[i] == 0x5A.toByte() && onDisk.copyOfRange(i, i + 64).contentEquals(marker)) {
                found = true
                break
            }
        }
        assertFalse(found)
    }

    @Test
    fun sealedHasValueSemantics() {
        val a = VaultCipher.Sealed(5, byteArrayOf(1, 2, 255.toByte()))
        val b = VaultCipher.Sealed(5, byteArrayOf(1, 2, 255.toByte()))
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(a, VaultCipher.Sealed(6, byteArrayOf(1, 2, 255.toByte())))
        assertNotEquals(a, VaultCipher.Sealed(5, byteArrayOf(1, 2, 3)))
        assertFalse(a.toString().contains("0102ff"))
        assertEquals("Sealed(plainSize=5, sha256=<redacted>)", a.toString())
    }

    @Test
    fun zeroByteAndShorterThanHeaderFilesAreRejected() {
        val sealed = VaultCipher.Sealed(0, sha(ByteArray(0)))
        for (length in listOf(0, 1, 10)) {
            val file = tmp.newFile()
            file.writeBytes(ByteArray(length) { 1 })
            assertRejected(file, sealed)
        }
    }

    @Test
    fun verifyOfEmptyPlaintext() {
        val (file, sealed) = seal(ByteArray(0))
        assertTrue(cipher.verify(file, id, sealed))
        assertFalse(cipher.verify(file, id, VaultCipher.Sealed(1, sealed.sha256)))
        assertFalse(cipher.verify(file, id, VaultCipher.Sealed(0, sha(byteArrayOf(1)))))
    }

    @Test
    fun thumbnailAndMetaPurposesRoundTripThroughFiles() {
        for (purpose in listOf(Purpose.THUMBNAIL, Purpose.META)) {
            val plain = bytes(9_000, seed = purpose.ordinal.toLong())
            val (file, sealed) = seal(plain, purpose)
            cipher.openStream(file, id, purpose).use { assertArrayEquals(plain, it.readBytes()) }
            cipher.openChannel(file, id, purpose).use { assertArrayEquals(plain, readAll(it)) }
            assertTrue(cipher.verify(file, id, sealed, purpose))
            assertFalse(cipher.verify(file, id, sealed, Purpose.ITEM))
        }
    }

    @Test
    fun encryptOntoAnExistingDestReplacesItCleanly() {
        val dest = tmp.newFile().also { it.writeBytes(bytes(50_000, seed = 1)) }
        val plain = bytes(100, seed = 2)
        val sealed = cipher.encrypt(ByteArrayInputStream(plain), dest, id)
        cipher.openStream(dest, id).use { assertArrayEquals(plain, it.readBytes()) }
        assertTrue(cipher.verify(dest, id, sealed))
        assertTrue(dest.length() < 1_000)
    }

    // 2. Stream and channel reads

    @Test
    fun channelReadsAllSizeIsPlaintextAndSeeks() {
        val plain = bytes(20_000)
        val (file, _) = seal(plain)
        cipher.openChannel(file, id).use { ch ->
            assertEquals(plain.size.toLong(), ch.size())
            assertArrayEquals(plain, readAll(ch))
            val size = plain.size
            for (pos in listOf(0, 1, 4095, 4096, 4097, size - 1, size)) {
                ch.position(pos.toLong())
                val expected = plain.copyOfRange(pos, minOf(size, pos + 5000))
                assertArrayEquals("pos $pos", expected, readFully(ch, 5000))
            }
            ch.position(size.toLong())
            assertEquals(-1, ch.read(ByteBuffer.allocate(10)))
        }
    }

    @Test
    fun channelOfEmptyFile() {
        val (file, _) = seal(ByteArray(0))
        cipher.openChannel(file, id).use { ch ->
            assertEquals(0L, ch.size())
            assertEquals(-1, ch.read(ByteBuffer.allocate(10)))
        }
    }

    // 3. Tamper

    private fun assertRejected(file: File, sealed: VaultCipher.Sealed) {
        assertThrows(Exception::class.java) {
            cipher.openStream(file, id).use { it.readBytes() }
        }
        assertThrows(Exception::class.java) {
            cipher.openChannel(file, id).use { readAll(it) }
        }
        assertFalse(cipher.verify(file, id, sealed))
    }

    @Test
    fun flippedMiddleByteIsRejected() {
        val (file, sealed) = seal(bytes(20_000))
        flip(file, file.length() / 2)
        assertRejected(file, sealed)
    }

    @Test
    fun flippedHeaderByteIsRejected() {
        val (file, sealed) = seal(bytes(20_000))
        flip(file, 3)
        assertRejected(file, sealed)
    }

    @Test
    fun truncatedByOneByteIsRejected() {
        val (file, sealed) = seal(bytes(20_000))
        RandomAccessFile(file, "rw").use { it.setLength(file.length() - 1) }
        assertRejected(file, sealed)
    }

    @Test
    fun truncatedByWholeSegmentIsRejected() {
        val (file, sealed) = seal(bytes(20_000))
        RandomAccessFile(file, "rw").use { it.setLength(file.length() - 4096) }
        assertRejected(file, sealed)
    }

    @Test
    fun appendedByteIsRejected() {
        val (file, sealed) = seal(bytes(20_000))
        file.appendBytes(byteArrayOf(1))
        assertRejected(file, sealed)
    }

    private fun flip(file: File, pos: Long) {
        RandomAccessFile(file, "rw").use {
            it.seek(pos)
            val b = it.read()
            it.seek(pos)
            it.write(b xor 0xFF)
        }
    }

    // 4. Wrong associated data

    @Test
    fun wrongItemIdOrPurposeFails() {
        val (file, sealed) = seal(bytes(10_000))
        for ((otherId, purpose) in listOf(43L to Purpose.ITEM, id to Purpose.THUMBNAIL)) {
            assertThrows(Exception::class.java) {
                cipher.openStream(file, otherId, purpose).use { it.readBytes() }
            }
            assertThrows(Exception::class.java) {
                cipher.openChannel(file, otherId, purpose).use { readAll(it) }
            }
            assertFalse(cipher.verify(file, otherId, sealed, purpose))
        }
    }

    // 5. verify

    @Test
    fun verifyAcceptsUntouchedAndRejectsWrongExpectation() {
        val plain = bytes(10_000)
        val (file, sealed) = seal(plain)
        assertTrue(cipher.verify(file, id, sealed))
        assertFalse(
            cipher.verify(file, id, VaultCipher.Sealed(sealed.plainSize + 1, sealed.sha256)),
        )
        assertFalse(
            cipher.verify(file, id, VaultCipher.Sealed(sealed.plainSize, sha(bytes(10_000, 8)))),
        )
    }

    // 6. Mid-way failure

    @Test
    fun failureMidwayLeavesNoFileAndRethrows() {
        val dest = File(tmp.root, "partial.bin")
        val failing = object : InputStream() {
            var n = 0
            override fun read(): Int = if (n++ < 100_000) 1 else throw IOException("boom")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (n >= 100_000) throw IOException("boom")
                val c = minOf(len, 100_000 - n)
                n += c
                return c
            }
        }
        val e = assertThrows(IOException::class.java) { cipher.encrypt(failing, dest, id) }
        assertEquals("boom", e.message)
        assertFalse(dest.exists())
    }

    // 7. Blobs

    @Test
    fun bytesRoundTripAndAreRandomized() {
        for (size in listOf(0, 1, 1000)) {
            val plain = bytes(size)
            val enc = cipher.encryptBytes(plain, id, Purpose.META)
            assertArrayEquals(plain, cipher.decryptBytes(enc, id, Purpose.META))
            assertNotEquals(enc.toList(), cipher.encryptBytes(plain, id, Purpose.META).toList())
        }
    }

    @Test
    fun bytesWrongIdOrPurposeFails() {
        val enc = cipher.encryptBytes(bytes(100), id, Purpose.META)
        assertThrows(Exception::class.java) { cipher.decryptBytes(enc, id + 1, Purpose.META) }
        assertThrows(Exception::class.java) { cipher.decryptBytes(enc, id, Purpose.THUMBNAIL) }
    }

    // 8. Associated data

    @Test
    fun associatedDataIsStableAndDistinct() {
        assertEquals("veil-vault/v1/META/-42", String(vaultAssociatedData(Purpose.META, -42)))
        val all = Purpose.values().flatMap { p ->
            listOf(1L, 2L, -1L, 12L, 112L).map { vaultAssociatedData(p, it).toList() }
        }
        assertEquals(all.size, all.toSet().size)
    }
}
