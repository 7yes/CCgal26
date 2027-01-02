package com.syes.mgalery.core.vault

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.PreviewLightDark
import com.syes.mgalery.R
import com.syes.mgalery.designsystem.theme.VeilTheme

/**
 * The once-per-session question before vault items leave Veil through the Sharesheet (plan §5.7):
 * the receiving app gets a decrypted copy that Veil cannot protect any more.
 */
@Composable
fun VaultShareDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.vault_share_title)) },
        text = { Text(stringResource(R.string.vault_share_body)) },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.action_share)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@PreviewLightDark
@Composable
private fun VaultShareDialogPreview() {
    VeilTheme { VaultShareDialog({}, {}) }
}
