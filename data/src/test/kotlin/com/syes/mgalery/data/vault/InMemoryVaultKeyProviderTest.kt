package com.syes.mgalery.data.vault

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.GeneralSecurityException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertSame
import org.junit.Test

class InMemoryVaultKeyProviderTest {
    private val data = ByteArray(10_000) { (it % 251).toByte() }
    private val aad = "item-1".toByteArray()

    @Test
    fun streamingAeadRoundTrips() {
        val streaming = InMemoryVaultKeyProvider().streamingAead()
        val sink = ByteArrayOutputStream()
        streaming.newEncryptingStream(sink, aad).use { it.write(data) }
        val plain = streaming
            .newDecryptingStream(ByteArrayInputStream(sink.toByteArray()), aad)
            .use { it.readBytes() }
        assertArrayEquals(data, plain)
    }

    @Test
    fun aeadRoundTrips() {
        val aead = InMemoryVaultKeyProvider().aead()
        assertArrayEquals(data, aead.decrypt(aead.encrypt(data, aad), aad))
    }

    @Test(expected = GeneralSecurityException::class)
    fun aeadRejectsWrongAssociatedData() {
        val aead = InMemoryVaultKeyProvider().aead()
        aead.decrypt(aead.encrypt(data, aad), "item-2".toByteArray())
    }

    @Test(expected = java.io.IOException::class)
    fun streamingAeadRejectsWrongAssociatedData() {
        val streaming = InMemoryVaultKeyProvider().streamingAead()
        val sink = ByteArrayOutputStream()
        streaming.newEncryptingStream(sink, aad).use { it.write(data) }
        streaming
            .newDecryptingStream(ByteArrayInputStream(sink.toByteArray()), "item-2".toByteArray())
            .use { it.readBytes() }
    }

    @Test(expected = GeneralSecurityException::class)
    fun differentProvidersHaveDifferentAeadKeys() {
        val cipher = InMemoryVaultKeyProvider().aead().encrypt(data, aad)
        InMemoryVaultKeyProvider().aead().decrypt(cipher, aad)
    }

    @Test(expected = java.io.IOException::class)
    fun differentProvidersHaveDifferentStreamKeys() {
        val sink = ByteArrayOutputStream()
        InMemoryVaultKeyProvider().streamingAead().newEncryptingStream(sink, aad)
            .use { it.write(data) }
        InMemoryVaultKeyProvider().streamingAead()
            .newDecryptingStream(ByteArrayInputStream(sink.toByteArray()), aad)
            .use { it.readBytes() }
    }

    @Test
    fun requireExistingKeysFollowsTheFlag() {
        val provider = InMemoryVaultKeyProvider()
        provider.requireExistingKeys()
        provider.keysExist = false
        val e = org.junit.Assert.assertThrows(VaultKeyException::class.java) {
            provider.requireExistingKeys()
        }
        org.junit.Assert.assertEquals("Vault key material is missing", e.message)
    }

    @Test
    fun sameProviderReturnsSameInstances() {
        val provider = InMemoryVaultKeyProvider()
        assertSame(provider.aead(), provider.aead())
        assertSame(provider.streamingAead(), provider.streamingAead())
    }
}
