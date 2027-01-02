package com.syes.mgalery.data.vault

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.crypto.tink.CleartextKeysetHandle
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.SharedPrefKeysetWriter
import com.google.crypto.tink.streamingaead.StreamingAeadConfig
import java.security.GeneralSecurityException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The Keystore itself is device-only; these tests cover the fail-closed behaviour around it with
 * a scripted [MasterKeyGate]. Robolectric has no AndroidKeyStore, which also lets us prove the
 * "Tink silently fell back to a cleartext keyset" path.
 */
@RunWith(RobolectricTestRunner::class)
class AndroidKeystoreVaultKeyProviderJvmTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private class ScriptedGate(var failure: Exception? = null) : MasterKeyGate {
        var calls = 0

        override fun ensureUsable() {
            calls++
            failure?.let { throw it }
        }
    }

    private fun prefs() = context.getSharedPreferences("veil_vault_keys", Context.MODE_PRIVATE)

    @Test
    fun gateFailureIsAVaultKeyExceptionAndWritesNothing() {
        val gate = ScriptedGate(GeneralSecurityException("keystore down"))
        val provider = AndroidKeystoreVaultKeyProvider(context, gate)

        assertThrows(VaultKeyException::class.java) { provider.aead() }
        assertThrows(VaultKeyException::class.java) { provider.streamingAead() }

        assertTrue(prefs().all.isEmpty())
    }

    @Test
    fun gateFailureIsNotCachedAndTheNextCallRetries() {
        val gate = ScriptedGate(GeneralSecurityException("keystore down"))
        val provider = AndroidKeystoreVaultKeyProvider(context, gate)
        assertThrows(VaultKeyException::class.java) { provider.aead() }
        val callsAfterFirst = gate.calls

        gate.failure = null
        // Robolectric has no Keystore, so Tink falls back to cleartext and we must still refuse.
        assertThrows(VaultKeyException::class.java) { provider.aead() }

        assertTrue(gate.calls > callsAfterFirst)
    }

    @Test
    fun aCleartextFallbackIsRefusedAndTheCleartextKeysetIsRemoved() {
        val provider = AndroidKeystoreVaultKeyProvider(context, ScriptedGate())

        assertThrows(VaultKeyException::class.java) { provider.aead() }
        assertThrows(VaultKeyException::class.java) { provider.streamingAead() }

        assertFalse(prefs().contains("veil_vault_keyset_aead"))
        assertFalse(prefs().contains("veil_vault_keyset_stream"))
    }

    @Test
    fun thePreferenceFileNameMatchesTheBackupRules() {
        // Pairs with :app BackupRulesTest, which hard-codes "veil_vault_keys.xml".
        assertEquals("veil_vault_keys", VAULT_KEYS_PREFS_FILE)
    }

    @Test
    fun anExistingKeysetSurvivesAKeystoreFailure() {
        prefs().edit().putString("veil_vault_keyset_aead", "00").commit()
        val provider = AndroidKeystoreVaultKeyProvider(
            context,
            ScriptedGate(GeneralSecurityException("keystore down")),
        )
        assertThrows(VaultKeyException::class.java) { provider.aead() }
        assertEquals("00", prefs().getString("veil_vault_keyset_aead", null))
    }

    @Test
    fun anExistingKeysetSurvivesEvenWhenTinkFallsBackAfterAPassingGate() {
        prefs().edit().putString("veil_vault_keyset_aead", "00").commit()
        val provider = AndroidKeystoreVaultKeyProvider(context, ScriptedGate())
        assertThrows(VaultKeyException::class.java) { provider.aead() }
        assertEquals("00", prefs().getString("veil_vault_keyset_aead", null))
    }

    @Test
    fun aStoredCleartextKeysetFailsClosedAndIsLeftUntouched() {
        StreamingAeadConfig.register()
        AeadConfig.register()
        val handle = KeysetHandle.generateNew(KeyTemplates.get("AES256_GCM"))
        CleartextKeysetHandle.write(
            handle,
            SharedPrefKeysetWriter(context, "veil_vault_keyset_aead", "veil_vault_keys"),
        )
        val stored = prefs().getString("veil_vault_keyset_aead", null)
        assertNotNull(stored)

        val gate = ScriptedGate()
        val e = assertThrows(VaultKeyException::class.java) {
            AndroidKeystoreVaultKeyProvider(context, gate).aead()
        }
        assertEquals("Vault keyset is stored unencrypted", e.message)
        assertEquals(stored, prefs().getString("veil_vault_keyset_aead", null))
    }

    @Test
    fun requireExistingKeysThrowsWhenNothingIsStoredAndCreatesNothing() {
        val provider = AndroidKeystoreVaultKeyProvider(context, ScriptedGate())

        val e = assertThrows(VaultKeyException::class.java) { provider.requireExistingKeys() }
        assertEquals("Vault key material is missing", e.message)
        assertTrue(prefs().all.isEmpty())
    }

    @Test
    fun requireExistingKeysThrowsUnlessBothKeysetsExist() {
        val provider = AndroidKeystoreVaultKeyProvider(context, ScriptedGate())
        prefs().edit().putString("veil_vault_keyset_aead", "00").commit()
        assertThrows(VaultKeyException::class.java) { provider.requireExistingKeys() }

        prefs().edit().putString("veil_vault_keyset_stream", "00").commit()
        provider.requireExistingKeys()
        assertNotNull(prefs().getString("veil_vault_keyset_stream", null))
    }
}
