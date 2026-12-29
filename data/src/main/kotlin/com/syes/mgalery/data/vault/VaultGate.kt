package com.syes.mgalery.data.vault

import java.io.IOException

/**
 * Whether vault content may be decrypted right now. The `:app` module owns the real policy (Veil
 * unlocked, or the Veil Keys gate open) and provides the binding; there is deliberately NO default
 * binding in `:data`, so a missing one fails the build instead of silently opening the vault.
 * [isOpen] must be cheap and thread-safe: it runs before every read.
 */
fun interface VaultGate {
    fun isOpen(): Boolean
}

/** Base of everything the vault content readers throw; [cause] is kept, never swallowed. */
sealed class VaultAccessException(message: String, cause: Throwable? = null) :
    IOException(message, cause)

/** The [VaultGate] is closed: nothing was read. */
class VaultLockedException : VaultAccessException("Vault is locked")

/** No such item, or a file the database names is gone. Carries only the numeric id. */
class VaultItemMissingException(vaultId: Long, cause: Throwable? = null) :
    VaultAccessException("Vault item $vaultId is missing", cause)

/** The item's ciphertext or metadata failed authentication or could not be parsed. */
class VaultCorruptException(vaultId: Long, cause: Throwable? = null) :
    VaultAccessException("Vault item $vaultId is corrupt", cause)
