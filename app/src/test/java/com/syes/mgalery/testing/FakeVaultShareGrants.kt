package com.syes.mgalery.testing

import com.syes.mgalery.data.vault.VaultShareGrant
import com.syes.mgalery.data.vault.VaultShareGrants
import com.syes.mgalery.data.vault.VaultShareResult

/**
 * Records what was asked and answers with provider-looking URIs. [result] overrides the answer
 * (Locked / Failed); [mimeType] is what the encrypted metadata "says".
 */
class FakeVaultShareGrants : VaultShareGrants {
    val calls = mutableListOf<List<Long>>()
    val revoked = mutableListOf<Collection<Long>>()
    var result: VaultShareResult? = null
    var mimeType = "image/png"
    var failure: Exception? = null

    override suspend fun grant(vaultIds: List<Long>): VaultShareResult {
        calls += vaultIds
        failure?.let { throw it }
        result?.let { return it }
        val ids = vaultIds.filter { it < 0 }.distinct()
        return VaultShareResult.Granted(
            ids.map { VaultShareGrant(it, uriOf(it), mimeType) },
        )
    }

    override fun revoke(vaultIds: Collection<Long>) {
        revoked += vaultIds
    }

    companion object {
        fun uriOf(vaultId: Long) = "content://com.syes.mgalery.vaultshare/token${-vaultId}/name.png"
    }
}
