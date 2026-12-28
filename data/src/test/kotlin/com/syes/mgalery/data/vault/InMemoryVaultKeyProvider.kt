package com.syes.mgalery.data.vault

import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.streamingaead.StreamingAeadConfig

/**
 * Test double with fresh in-memory keysets (Robolectric has no AndroidKeyStore, so the real
 * provider is device-only). Each instance has its own keys. [keysExist] simulates whether key
 * material was persisted; set it to false to make [requireExistingKeys] fail.
 */
class InMemoryVaultKeyProvider(var keysExist: Boolean = true) : VaultKeyProvider {
    private val streaming: StreamingAead
    private val blob: Aead

    init {
        StreamingAeadConfig.register()
        AeadConfig.register()
        streaming = KeysetHandle.generateNew(KeyTemplates.get("AES256_GCM_HKDF_4KB"))
            .getPrimitive(RegistryConfiguration.get(), StreamingAead::class.java)
        blob = KeysetHandle.generateNew(KeyTemplates.get("AES256_GCM"))
            .getPrimitive(RegistryConfiguration.get(), Aead::class.java)
    }

    override fun streamingAead(): StreamingAead = streaming

    override fun aead(): Aead = blob

    override fun requireExistingKeys() {
        if (!keysExist) throw VaultKeyException("Vault key material is missing")
    }
}
