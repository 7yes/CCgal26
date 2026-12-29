package com.syes.mgalery.data.vault

import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VaultCipherCancellationTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val cipher = VaultCipher(InMemoryVaultKeyProvider())
    private val plain = randomBytes(500_000, 3)

    @Test
    fun `stops mid-stream, throws CancellationException and leaves no destination`() {
        val dest = File(tmp.root, "dest")
        var checks = 0

        assertThrows(CancellationException::class.java) {
            cipher.encrypt(
                ByteArrayInputStream(plain),
                dest,
                7,
                shouldContinue = { ++checks < 3 },
            )
        }

        assertEquals(3, checks)
        assertFalse(dest.exists())
    }

    @Test
    fun `a stop also removes a pre-existing destination`() {
        val dest = tmp.newFile("dest").also { it.writeText("old") }

        assertThrows(CancellationException::class.java) {
            cipher.encrypt(ByteArrayInputStream(plain), dest, 7, shouldContinue = { false })
        }

        assertFalse(dest.exists())
    }

    @Test
    fun `checks the hook at least once per buffer`() {
        var checks = 0

        cipher.encrypt(
            ByteArrayInputStream(plain),
            File(tmp.root, "dest"),
            7,
            shouldContinue = { checks++ >= 0 },
        )

        // 500,000 bytes in 64 KiB buffers: 8 reads.
        assertTrue("checked $checks times", checks >= 8)
    }

    @Test
    fun `without a stop the result is unchanged`() {
        val dest = File(tmp.root, "dest")

        val sealed = cipher.encrypt(ByteArrayInputStream(plain), dest, 7, shouldContinue = { true })

        assertEquals(plain.size.toLong(), sealed.plainSize)
        assertArrayEquals(plain, cipher.openStream(dest, 7).use { it.readBytes() })
    }
}
