package com.syes.mgalery.data.vault

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.ByteBuffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Device-only: the vault's storage, cipher and the real AndroidKeyStore together, on the real
 * filesystem (hard-link commit, fsync and the seekable channel are things only a device proves).
 */
@RunWith(AndroidJUnit4::class)
class VaultStackTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val storage = VaultStorage(context)
    private val cipher = VaultCipher(AndroidKeystoreVaultKeyProvider(context))
    private val created = mutableListOf<String>()
    private val plain = ByteArray(300_000) { (it * 31 % 251).toByte() }

    @After
    fun cleanUp() {
        created.forEach(storage::delete)
    }

    private fun sealIntoVault(itemId: Long): Pair<String, VaultCipher.Sealed> {
        val tmp = storage.newTmpFile()
        val sealed = ByteArrayInputStream(plain).use { cipher.encrypt(it, tmp, itemId) }
        val name = storage.newName()
        storage.commitItem(tmp, name)
        created += name
        assertFalse("the tmp file is gone after the commit", tmp.exists())
        return name to sealed
    }

    @Test
    fun commitMovesTheEncryptedFileAndRefusesToOverwrite() {
        val (name, _) = sealIntoVault(itemId = -11)
        assertTrue(storage.itemFile(name).isFile)

        val second = storage.newTmpFile()
        ByteArrayInputStream(plain).use { cipher.encrypt(it, second, -12) }
        try {
            storage.commitItem(second, name)
            fail("committing onto an existing name must fail")
        } catch (expected: IOException) {
            // The first file stays; the caller still owns the tmp file.
        }
        assertTrue(second.exists())
        second.delete()
    }

    @Test
    fun theStoredFileDecryptsAndVerifiesWithTheRealKeystore() {
        val (name, sealed) = sealIntoVault(itemId = -21)
        val file = storage.itemFile(name)

        assertTrue(cipher.verify(file, -21, sealed))
        assertFalse("another item id must not open it", cipher.verify(file, -22, sealed))
        assertArrayEquals(plain, cipher.openStream(file, -21).use { it.readBytes() })
    }

    @Test
    fun theSeekableChannelReadsFromTheRealFile() {
        val (name, _) = sealIntoVault(itemId = -31)
        cipher.openChannel(storage.itemFile(name), -31).use { channel ->
            assertEquals(plain.size.toLong(), channel.size())
            val offset = 123_457
            val buffer = ByteBuffer.allocate(5_000)
            channel.position(offset.toLong())
            while (buffer.hasRemaining()) {
                if (channel.read(buffer) < 0) break
            }
            assertArrayEquals(plain.copyOfRange(offset, offset + 5_000), buffer.array())
        }
    }

    @Test
    fun sweepRemovesAnOldOrphanAndKeepsAKnownFile() {
        val (known, _) = sealIntoVault(itemId = -41)
        val (orphan, _) = sealIntoVault(itemId = -42)
        val longAgo = System.currentTimeMillis() - 2 * 60 * 60 * 1000L
        assertTrue(storage.itemFile(orphan).setLastModified(longAgo))

        val result = storage.sweep(
            knownItemNames = setOf(known),
            knownThumbNames = emptySet(),
            graceMs = 60 * 60 * 1000L,
        )

        assertTrue(result.orphanItems >= 1)
        assertTrue(storage.itemFile(known).exists())
        assertFalse(storage.itemFile(orphan).exists())
    }
}
