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
import kotlinx.coroutines.launch

/** What to tell the user after a consent round trip (spec §7: "Cancelled" when declined). */
sealed interface TrashMessage {
    /** Carries the IDs so the snackbar's Undo can restore them. */
    data class MovedToBin(val mediaIds: List<Long>) : TrashMessage

    data class Restored(val count: Int) : TrashMessage

    data class Deleted(val count: Int) : TrashMessage

    data object Cancelled : TrashMessage

    /**
     * Share or delete was asked for an item stored in the encrypted vault. Both are routed properly
     * in plan Tasks 18 (delete) and 19 (share); until then they are refused here, never run against
     * MediaStore.
     */
    data object NotAvailableForPrivate : TrashMessage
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

        TrashMessage.NotAvailableForPrivate ->
            resources.getString(R.string.private_item_not_available_yet)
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
