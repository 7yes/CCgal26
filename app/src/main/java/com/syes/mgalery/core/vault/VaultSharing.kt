package com.syes.mgalery.core.vault

import com.syes.mgalery.core.image.VaultKind
import com.syes.mgalery.core.image.parseVaultUri
import com.syes.mgalery.core.privacy.isVaultId
import com.syes.mgalery.data.vault.VaultShareGrants
import com.syes.mgalery.data.vault.VaultShareResult
import com.syes.mgalery.domain.model.ShareItem
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException

/** What [VaultSharing.prepare] made of a selection. */
sealed interface VaultSharePreparation {
    /** Every item has a URI another app can read: MediaStore for ordinary items, the share provider for vault ones. */
    data class Ready(val items: List<ShareItem>) : VaultSharePreparation

    /** The vault gate is closed: nothing was granted, nothing may be shared. */
    data object Locked : VaultSharePreparation

    /** An item could not be read (missing, corrupt, keys lost): nothing was granted. */
    data object Failed : VaultSharePreparation
}

/**
 * Sharing of vault items for every screen (grid, viewer, Keys browser), plan §5.7.
 *
 * - [needsConfirmation] / [confirm]: the first share per Veil session that includes a vault item
 *   asks "Sharing sends a decrypted copy to the other app. Veil can't protect it after that."
 *   once. DECISION: the flag lives in this singleton, so it resets only when the process dies. A
 *   lock does NOT reset it: opening the Sharesheet relocks Veil (spec 3.4), so resetting on lock
 *   would ask again on every single share, which is a nag, not a session.
 * - [prepare]: swaps `veil-vault://` items for share-provider URIs granted right now (the gate
 *   must be open; the data layer refuses otherwise) and keeps every other item as it is.
 */
@Singleton
class VaultSharing @Inject constructor(private val grants: VaultShareGrants) {
    @Volatile
    private var confirmed = false

    /** True while the question has not been answered yes and [mediaIds] include a vault item. */
    fun needsConfirmation(mediaIds: Collection<Long>): Boolean =
        !confirmed && mediaIds.any(::isVaultId)

    fun confirm() {
        confirmed = true
    }

    /** Never throws (but cancellation): an unexpected failure is [VaultSharePreparation.Failed]. */
    suspend fun prepare(items: List<ShareItem>): VaultSharePreparation {
        val vaultIds = items.mapNotNull { vaultIdOf(it) }
        if (vaultIds.isEmpty()) return VaultSharePreparation.Ready(items)
        val result = try {
            grants.grant(vaultIds)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return VaultSharePreparation.Failed
        }
        return when (result) {
            VaultShareResult.Locked -> VaultSharePreparation.Locked

            VaultShareResult.Failed -> VaultSharePreparation.Failed

            is VaultShareResult.Granted -> {
                val byId = result.items.associateBy { it.vaultId }
                val mapped = items.map { item ->
                    val id = vaultIdOf(item) ?: return@map item
                    val grant = byId[id] ?: return VaultSharePreparation.Failed
                    ShareItem(grant.uri, grant.mimeType)
                }
                VaultSharePreparation.Ready(mapped)
            }
        }
    }

    private fun vaultIdOf(item: ShareItem): Long? =
        parseVaultUri(item.uri)?.takeIf { it.kind == VaultKind.Item }?.id
}
