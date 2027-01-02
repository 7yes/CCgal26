package com.syes.mgalery.data.vault

import com.google.crypto.tink.Aead
import com.google.crypto.tink.StreamingAead

/** Source of the vault's cryptographic primitives. A seam so unit tests need no Keystore. */
interface VaultKeyProvider {
    /** Seekable streaming cipher for files (AES256_GCM_HKDF_4KB). */
    fun streamingAead(): StreamingAead

    /** Cipher for small blobs such as metadata and thumbnails (AES256_GCM). */
    fun aead(): Aead

    /**
     * Throws [VaultKeyException] ("Vault key material is missing") unless the stored key material
     * already exists. Never creates anything.
     *
     * [streamingAead] and [aead] create fresh keys when none are stored, so a lost preference file
     * would silently start a NEW key and orphan every file already encrypted. Callers (the move
     * pipeline) MUST call this first whenever the database or the vault directory already holds
     * items, and treat the failure as "vault unavailable", not as a reason to start over.
     */
    fun requireExistingKeys()
}

/** The vault key could not be created or loaded (Keystore or keyset storage failure). */
class VaultKeyException(message: String, cause: Throwable? = null) : Exception(message, cause)
