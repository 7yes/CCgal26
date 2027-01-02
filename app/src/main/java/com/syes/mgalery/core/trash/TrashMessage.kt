package com.syes.mgalery.core.trash

import android.content.res.Resources
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalResources
import com.syes.mgalery.R
import com.syes.mgalery.core.share.MAX_SHARE_COUNT
import kotlinx.coroutines.launch

/** What to tell the user after a consent round trip (spec §7: "Cancelled" when declined). */
sealed interface TrashMessage {
    /** Carries the IDs so the snackbar's Undo can restore them. */
    data class MovedToBin(val mediaIds: List<Long>) : TrashMessage

    data class Restored(val count: Int) : TrashMessage

    data class Deleted(val count: Int) : TrashMessage

    data object Cancelled : TrashMessage

    /** A share that includes vault items was asked for while the vault gate is closed (Task 19). */
    data object ShareLocked : TrashMessage

    /** A share with vault items asked for more than `MAX_SHARE_COUNT` items: nothing was granted. */
    data object ShareTooMany : TrashMessage

    /** A share that includes vault items could not be prepared (an item missing or corrupt). */
    data object ShareFailed : TrashMessage

    /**
     * Vault items were deleted for good (no bin, no Undo). [kept] were refused because they are
     * still being secured or restored.
     */
    data class VaultDeleted(val deleted: Int, val kept: Int = 0, val failed: Int = 0) :
        TrashMessage

    /** Nothing was deleted from the vault (locked, or an unexpected failure). */
    data object VaultDeleteFailed : TrashMessage
}

/** Shows [message] in place of the current one; returns true when the user tapped Undo. */
suspend fun SnackbarHostState.showTrashMessage(
    resources: Resources,
    message: TrashMessage,
): Boolean {
    val text = when (message) {
        is TrashMessage.MovedToBin -> resources.getQuantityString(
            R.plurals.trash_moved,
            message.mediaIds.size,
            message.mediaIds.size,
        )

        is TrashMessage.Restored ->
            resources.getQuantityString(R.plurals.trash_restored, message.count, message.count)

        is TrashMessage.Deleted ->
            resources.getQuantityString(R.plurals.trash_deleted, message.count, message.count)

        TrashMessage.Cancelled -> resources.getString(R.string.trash_cancelled)

        TrashMessage.ShareLocked -> resources.getString(R.string.vault_share_locked)

        TrashMessage.ShareFailed -> resources.getString(R.string.vault_share_failed)

        TrashMessage.ShareTooMany -> resources.getQuantityString(
            R.plurals.share_too_many,
            MAX_SHARE_COUNT,
            MAX_SHARE_COUNT,
        )

        is TrashMessage.VaultDeleted -> vaultDeletedText(resources, message)

        TrashMessage.VaultDeleteFailed -> resources.getString(R.string.vault_delete_failed)
    }
    val undo = if (message is TrashMessage.MovedToBin) {
        resources.getString(R.string.action_undo)
    } else {
        null
    }
    currentSnackbarData?.dismiss()
    val result = showSnackbar(
        message = text,
        actionLabel = undo,
        duration = if (undo != null) SnackbarDuration.Long else SnackbarDuration.Short,
    )
    return result == SnackbarResult.ActionPerformed
}

private fun vaultDeletedText(resources: Resources, message: TrashMessage.VaultDeleted): String {
    val kept = if (message.kept > 0) {
        resources.getQuantityString(R.plurals.vault_delete_kept, message.kept, message.kept)
    } else {
        null
    }
    val failed = if (message.failed > 0) {
        resources.getQuantityString(
            R.plurals.vault_delete_failed_count,
            message.failed,
            message.failed,
        )
    } else {
        null
    }
    val deleted = if (message.deleted > 0) {
        resources.getQuantityString(R.plurals.vault_deleted, message.deleted, message.deleted)
    } else {
        null
    }
    return listOfNotNull(deleted, kept, failed).joinToString(". ")
}

/**
 * Shows trash feedback in [snackbarHostState] without blocking the caller (an effect collector must
 * not wait for a snackbar); [onUndo] gets the moved IDs when the user taps Undo.
 */
@Composable
fun rememberTrashMessages(
    snackbarHostState: SnackbarHostState,
    onUndo: (mediaIds: List<Long>) -> Unit = {},
): (TrashMessage) -> Unit {
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val currentOnUndo by rememberUpdatedState(onUndo)
    return remember(resources, snackbarHostState, scope) {
        { message ->
            scope.launch {
                val undo = snackbarHostState.showTrashMessage(resources, message)
                if (undo && message is TrashMessage.MovedToBin) currentOnUndo(message.mediaIds)
            }
        }
    }
}
