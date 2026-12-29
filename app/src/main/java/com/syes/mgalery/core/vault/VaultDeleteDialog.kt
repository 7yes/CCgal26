package com.syes.mgalery.core.vault

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.PreviewLightDark
import com.syes.mgalery.R
import com.syes.mgalery.designsystem.theme.VeilTheme

/**
 * The question before a vault item is deleted for good (spec §5.4: permanent, no Recycle bin, no
 * Undo). Vault items only: it names the count and says it cannot be undone. A selection that also
 * holds ordinary pictures says what happens to each kind in the same dialog: the ordinary ones go to
 * the Recycle bin (with Undo), the private ones are erased.
 */
@Composable
fun VaultDeleteDialog(confirm: DeleteConfirm, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val title = if (confirm.mixed) {
        val total = confirm.ordinary + confirm.vault
        pluralStringResource(R.plurals.vault_delete_mixed_title, total, total)
    } else {
        pluralStringResource(R.plurals.vault_delete_title, confirm.vault, confirm.vault)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            if (confirm.mixed) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        pluralStringResource(
                            R.plurals.vault_delete_mixed_bin,
                            confirm.ordinary,
                            confirm.ordinary,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        pluralStringResource(
                            R.plurals.vault_delete_mixed_private,
                            confirm.vault,
                            confirm.vault,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            } else {
                Text(stringResource(R.string.vault_delete_body))
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    stringResource(
                        if (confirm.mixed) {
                            R.string.vault_delete_action
                        } else {
                            R.string.vault_delete_action_permanent
                        },
                    ),
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@PreviewLightDark
@Composable
private fun VaultDeleteDialogPreview() {
    VeilTheme { VaultDeleteDialog(DeleteConfirm(ordinary = 0, vault = 2), {}, {}) }
}

@PreviewLightDark
@Composable
private fun VaultDeleteMixedDialogPreview() {
    VeilTheme { VaultDeleteDialog(DeleteConfirm(ordinary = 3, vault = 2), {}, {}) }
}
