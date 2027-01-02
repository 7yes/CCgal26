package com.syes.mgalery.data.vault

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import javax.inject.Inject

/**
 * Encrypts and decrypts vault content. Every ciphertext is bound (via associated data) to its
 * item id and purpose, so files and blobs cannot be swapped between items or purposes.
 */
class VaultCipher @Inject constructor(private val keys: VaultKeyProvider) {
    /**
     * What the vault stores about a plaintext it just encrypted. The plaintext hash is for the
     * in-memory/journal VERIFYING step only: never log it and never persist it outside the
     * encrypted metadata blob (it would let someone with the disk confirm a known file).
     */
    class Sealed(val plainSize: Long, val sha256: ByteArray) {
        override fun equals(other: Any?): Boolean =
            other is Sealed && plainSize == other.plainSize && sha256.contentEquals(other.sha256)

        override fun hashCode(): Int = 31 * plainSize.hashCode() + sha256.contentHashCode()

        override fun toString(): String = "Sealed(plainSize=$plainSize, sha256=<redacted>)"
    }

    enum class Purpose { ITEM, THUMBNAIL, META }

    /**
     * Streams [source] into the encrypted file [dest], computing the plaintext SHA-256 and size on
     * the way. Does NOT close [source]. An existing [dest] is replaced (truncated). On failure the
     * partial [dest] is deleted (also when it pre-existed) and the error is rethrown. The file is
     * synced to disk before returning; no renaming happens here.
     *
     * [shouldContinue] is checked before every buffer; when it answers false the partial [dest] is
     * deleted and a [CancellationException] is thrown (the caller was stopped, e.g. by WorkManager).
     */
    fun encrypt(
        source: InputStream,
        dest: File,
        itemId: Long,
        purpose: Purpose = Purpose.ITEM,
        shouldContinue: () -> Boolean = { true },
    ): Sealed {
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        try {
            FileOutputStream(dest).use { fos ->
                val raw = NonClosingOutputStream(fos)
                keys.streamingAead().newEncryptingStream(
                    raw,
                    vaultAssociatedData(purpose, itemId),
                ).use { out ->
                    val buf = ByteArray(BUFFER_SIZE)
                    while (true) {
                        if (!shouldContinue()) throw CancellationException("Encryption stopped")
                        val n = source.read(buf)
                        if (n < 0) break
                        digest.update(buf, 0, n)
                        out.write(buf, 0, n)
                        size += n
                    }
                }
                fos.fd.sync()
            }
        } catch (t: Throwable) {
            dest.delete()
            throw t
        }
        return Sealed(size, digest.digest())
    }

    /** Sequential decrypting stream (caller closes). */
    fun openStream(file: File, itemId: Long, purpose: Purpose = Purpose.ITEM): InputStream {
        val input = FileInputStream(file)
        return try {
            keys.streamingAead().newDecryptingStream(input, vaultAssociatedData(purpose, itemId))
        } catch (t: Throwable) {
            input.close()
            throw t
        }
    }

    /**
     * Seekable decrypting channel (caller closes); size() is the plaintext size.
     *
     * Integrity is only guaranteed per segment, as each segment is read: the 1-byte priming read
     * authenticates segment 0 only, and size() is derived from the ciphertext length, not
     * authenticated. A truncated or tampered later segment surfaces only when it is read. [verify]
     * is the only whole-file authenticity check.
     */
    fun openChannel(
        file: File,
        itemId: Long,
        purpose: Purpose = Purpose.ITEM,
    ): SeekableByteChannel {
        val raf = java.io.RandomAccessFile(file, "r")
        return try {
            val channel = keys.streamingAead()
                .newSeekableDecryptingChannel(raf.channel, vaultAssociatedData(purpose, itemId))
            // Tink only knows the plaintext size after a first read, so prime it here.
            channel.read(ByteBuffer.allocate(1))
            channel.position(0)
            channel
        } catch (t: Throwable) {
            raf.close()
            throw t
        }
    }

    /**
     * Decrypts the whole file and checks plaintext size and SHA-256 against [expected]. Returns
     * false on any mismatch, truncation or authentication failure.
     */
    fun verify(
        file: File,
        itemId: Long,
        expected: Sealed,
        purpose: Purpose = Purpose.ITEM,
    ): Boolean = try {
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        openStream(file, itemId, purpose).use { input ->
            val buf = ByteArray(BUFFER_SIZE)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
                size += n
            }
        }
        size == expected.plainSize && MessageDigest.isEqual(digest.digest(), expected.sha256)
    } catch (_: Exception) {
        false
    }

    /** Small payloads (metadata, thumbnails in memory); uses the AEAD, not the streaming cipher. */
    fun encryptBytes(plain: ByteArray, itemId: Long, purpose: Purpose): ByteArray =
        keys.aead().encrypt(plain, vaultAssociatedData(purpose, itemId))

    fun decryptBytes(cipher: ByteArray, itemId: Long, purpose: Purpose): ByteArray =
        keys.aead().decrypt(cipher, vaultAssociatedData(purpose, itemId))

    private companion object {
        const val BUFFER_SIZE = 64 * 1024
    }
}

/** Lets the encrypting stream finalize without closing the file, so it can be synced first. */
private class NonClosingOutputStream(out: OutputStream) : FilterOutputStream(out) {
    override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)

    override fun close() = flush()
}

internal fun vaultAssociatedData(purpose: VaultCipher.Purpose, itemId: Long): ByteArray =
    "veil-vault/v1/${purpose.name}/$itemId".toByteArray(Charsets.US_ASCII)
