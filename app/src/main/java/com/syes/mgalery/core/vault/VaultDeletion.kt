package com.syes.mgalery.core.vault

import com.syes.mgalery.core.trash.TrashMessage
import com.syes.mgalery.domain.model.VaultDeleteOutcome
import com.syes.mgalery.domain.usecase.vault.DeleteVaultItems
import javax.inject.Inject
import kotlinx.coroutines.CancellationException

/**
 * What a delete of a selection (grid, Keys browser) or a viewed picture is about to do: [ordinary]
 * pictures go to the Recycle bin (with Undo), [vault] encrypted items are deleted for good. Shown
 * in a confirmation dialog whenever [vault] > 0: a vault deletion is never started without it.
 */
data class DeleteConfirm(val ordinary: Int, val vault: Int) {
    val mixed: Boolean get() = ordinary > 0 && vault > 0

    companion object {
        /** Null when the ids hold no vault item: the ordinary delete needs no extra question. */
        fun of(ids: Collection<Long>): DeleteConfirm? {
            val vault = ids.count { it < 0 }
            return if (vault ==
                0
            ) {
                null
            } else {
                DeleteConfirm(ordinary = ids.size - vault, vault = vault)
            }
        }
    }
}

/**
 * What to tell the user ([message], null when nothing happened) and whether the ordinary part of a
 * mixed delete may go on ([proceed]): not when the vault was locked or an item failed, so the
 * user keeps the selection and can retry the whole thing.
 */
data class VaultDeleteResult(val message: TrashMessage?, val proceed: Boolean)

/**
 * Permanent deletion of vault items for every screen: the grid, the viewer and the Keys browser
 * share it. It only ever runs AFTER the user confirmed ([DeleteConfirm]); it asks the repository
 * (which needs the vault gate open) and turns the outcome into the message to show.
 */
class VaultDeleter @Inject constructor(private val deleteVaultItems: DeleteVaultItems) {
    /** Never throws (but cancellation): an unexpected failure is [TrashMessage.VaultDeleteFailed]. */
    suspend fun delete(vaultIds: Collection<Long>): VaultDeleteResult {
        if (vaultIds.isEmpty()) return VaultDeleteResult(null, proceed = true)
        return try {
            resultFor(deleteVaultItems(vaultIds.toList()))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            VaultDeleteResult(TrashMessage.VaultDeleteFailed, proceed = false)
        }
    }

    private fun resultFor(outcome: VaultDeleteOutcome): VaultDeleteResult = when {
        outcome.locked -> VaultDeleteResult(TrashMessage.VaultDeleteFailed, proceed = false)

        outcome.deleted == 0 && outcome.busy == 0 && outcome.failed == 0 ->
            VaultDeleteResult(null, proceed = true)

        else -> VaultDeleteResult(
            TrashMessage.VaultDeleted(outcome.deleted, outcome.busy, outcome.failed),
            proceed = outcome.failed == 0,
        )
    }
}
