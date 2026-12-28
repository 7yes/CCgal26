package com.syes.mgalery.data.vault

import android.content.Context
import com.google.crypto.tink.Aead
import com.google.crypto.tink.BinaryKeysetReader
import com.google.crypto.tink.CleartextKeysetHandle
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import com.google.crypto.tink.integration.android.AndroidKeystoreKmsClient
import com.google.crypto.tink.streamingaead.StreamingAeadConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Proves the Keystore master key is usable BEFORE a keyset is built. Tink 1.24 swallows a Keystore
 * failure when creating a keyset and writes it UNENCRYPTED, so we must fail first.
 */
internal fun interface MasterKeyGate {
    /** Throws if the master key cannot be created or used for a round trip. */
    fun ensureUsable()
}

/** Creates the master key if absent and runs an encrypt/decrypt round trip with it. */
internal object KeystoreMasterKeyGate : MasterKeyGate {
    override fun ensureUsable() {
        // Generates the key if missing and self-tests it; throws instead of degrading.
        val aead = AndroidKeystoreKmsClient.getOrGenerateNewAeadKey(MASTER_KEY_URI)
        val probe = ByteArray(PROBE_SIZE) { it.toByte() }
        val aad = "veil-vault/preflight".toByteArray(Charsets.US_ASCII)
        check(aead.decrypt(aead.encrypt(probe, aad), aad).contentEquals(probe)) {
            "Keystore master key round trip failed"
        }
    }

    private const val PROBE_SIZE = 16
}

private const val MASTER_KEY_URI = "android-keystore://veil_vault_master"

/** The preferences file holding the wrapped keysets; the backup rules exclude it by this name. */
internal const val VAULT_KEYS_PREFS_FILE = "veil_vault_keys"

/**
 * Vault keys held in two Tink keysets (stream and blob), both wrapped by ONE Android Keystore
 * AES-256-GCM master key. The keysets live in the dedicated `veil_vault_keys` preferences file so
 * the backup rules can exclude it by name: a restored keyset could not be unwrapped anyway, and
 * a restored vault without its key would be unreadable.
 *
 * The master key needs no user authentication (the app-level lock is the only gate). It is
 * hardware-backed (TEE) where available; Tink's Keystore client offers no way to request
 * StrongBox, so we do not claim it.
 *
 * Fail closed: Tink would write a keyset in CLEARTEXT if the Keystore master key failed while the
 * preference was absent. So [gate] runs first, and after building we require
 * `isUsingKeystore()`; otherwise the keyset just written is removed and [VaultKeyException] thrown.
 *
 * Primitives are created lazily and once; any Keystore or keyset failure surfaces as
 * [VaultKeyException] and is retried on the next call (nothing is cached on failure).
 */
@Singleton
class AndroidKeystoreVaultKeyProvider internal constructor(
    private val context: Context,
    private val gate: MasterKeyGate,
) : VaultKeyProvider {
    @Inject
    constructor(@ApplicationContext context: Context) : this(context, KeystoreMasterKeyGate)

    private val streamingAead: StreamingAead by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        create("stream") {
            val handle = keyset(KEYSET_STREAM, "AES256_GCM_HKDF_4KB")
            handle.getPrimitive(RegistryConfiguration.get(), StreamingAead::class.java)
        }
    }

    private val aead: Aead by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        create("blob") {
            val handle = keyset(KEYSET_AEAD, "AES256_GCM")
            handle.getPrimitive(RegistryConfiguration.get(), Aead::class.java)
        }
    }

    override fun streamingAead(): StreamingAead = streamingAead

    override fun aead(): Aead = aead

    override fun requireExistingKeys() {
        val prefs = context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
        if (!prefs.contains(KEYSET_STREAM) || !prefs.contains(KEYSET_AEAD)) {
            throw VaultKeyException("Vault key material is missing")
        }
    }

    /**
     * True when both keysets exist, are wrapped by the Keystore master key and are not readable
     * as cleartext keysets. Loads (and so may create) the keys.
     */
    fun isKeysetProtectedByKeystore(): Boolean {
        streamingAead()
        aead()
        val prefs = context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
        return listOf(KEYSET_STREAM, KEYSET_AEAD).all { name ->
            val stored = prefs.getString(name, null) ?: return@all false
            !isCleartextKeyset(stored)
        }
    }

    private fun isCleartextKeyset(hex: String): Boolean = try {
        val bytes =
            ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        CleartextKeysetHandle.read(BinaryKeysetReader.withBytes(bytes))
        true
    } catch (_: Exception) {
        false
    }

    private fun keyset(name: String, template: String): KeysetHandle {
        val prefs = context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
        val existing = prefs.getString(name, null)
        // An already-stored cleartext keyset fails closed and is left untouched: a human or a
        // later migration decides what to do with it.
        if (existing != null && isCleartextKeyset(existing)) {
            throw VaultKeyException("Vault keyset is stored unencrypted")
        }
        gate.ensureUsable()
        val existedBefore = prefs.contains(name)
        val manager = AndroidKeysetManager.Builder()
            .withSharedPref(context, name, PREFS_FILE)
            .withKeyTemplate(KeyTemplates.get(template))
            .withMasterKeyUri(MASTER_KEY_URI)
            .build()
        if (!manager.isUsingKeystore) {
            // Only remove what Tink just wrote (a cleartext keyset); never a pre-existing entry,
            // which may be the only copy of a real key.
            if (!existedBefore) prefs.edit().remove(name).commit()
            throw VaultKeyException("The Android Keystore is not protecting the vault key")
        }
        return manager.keysetHandle
    }

    private inline fun <T> create(what: String, block: () -> T): T = try {
        registerConfigs()
        block()
    } catch (e: VaultKeyException) {
        throw e
    } catch (e: Exception) {
        throw VaultKeyException("Could not load the vault $what key", e)
    }

    private companion object {
        const val PREFS_FILE = VAULT_KEYS_PREFS_FILE
        const val KEYSET_STREAM = "veil_vault_keyset_stream"
        const val KEYSET_AEAD = "veil_vault_keyset_aead"

        val configsRegistered: Unit by lazy {
            StreamingAeadConfig.register()
            AeadConfig.register()
        }

        fun registerConfigs() = configsRegistered
    }
}
