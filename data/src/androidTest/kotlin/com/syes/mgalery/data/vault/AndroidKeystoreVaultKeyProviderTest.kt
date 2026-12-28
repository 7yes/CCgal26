package com.syes.mgalery.data.vault

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.crypto.tink.BinaryKeysetReader
import com.google.crypto.tink.CleartextKeysetHandle
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Device-only: needs the real AndroidKeyStore. */
@RunWith(AndroidJUnit4::class)
class AndroidKeystoreVaultKeyProviderTest {
    private val provider =
        AndroidKeystoreVaultKeyProvider(ApplicationProvider.getApplicationContext())
    private val data = ByteArray(9_000) { (it % 251).toByte() }
    private val aad = "item-1".toByteArray()

    @Test
    fun aeadRoundTrips() {
        val aead = provider.aead()
        assertArrayEquals(data, aead.decrypt(aead.encrypt(data, aad), aad))
    }

    @Test
    fun streamingAeadRoundTrips() {
        val streaming = provider.streamingAead()
        val sink = ByteArrayOutputStream()
        streaming.newEncryptingStream(sink, aad).use { it.write(data) }
        val plain = streaming
            .newDecryptingStream(ByteArrayInputStream(sink.toByteArray()), aad)
            .use { it.readBytes() }
        assertArrayEquals(data, plain)
    }

    @Test
    fun sameInstanceReturnsSameKeyAcrossCalls() {
        assertSame(provider.aead(), provider.aead())
        val cipher = provider.aead().encrypt(data, aad)
        assertArrayEquals(data, provider.aead().decrypt(cipher, aad))
    }

    @Test
    fun theStoredKeysetsAreWrappedByTheKeystoreNotCleartext() {
        assertTrue(provider.isKeysetProtectedByKeystore())
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("veil_vault_keys", Context.MODE_PRIVATE)
        for (name in listOf("veil_vault_keyset_stream", "veil_vault_keyset_aead")) {
            val hex = prefs.getString(name, null)
            assertNotNull(name, hex)
            val bytes = ByteArray(hex!!.length / 2) {
                hex.substring(it * 2, it * 2 + 2).toInt(16).toByte()
            }
            assertThrows(Exception::class.java) {
                CleartextKeysetHandle.read(BinaryKeysetReader.withBytes(bytes))
            }
        }
        provider.requireExistingKeys()
    }

    @Test
    fun newInstanceReloadsTheSameStoredKey() {
        val cipher = provider.aead().encrypt(data, aad)
        val reloaded = AndroidKeystoreVaultKeyProvider(ApplicationProvider.getApplicationContext())
        assertArrayEquals(data, reloaded.aead().decrypt(cipher, aad))
    }
}
