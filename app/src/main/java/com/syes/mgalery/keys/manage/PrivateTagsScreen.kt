package com.syes.mgalery.keys.manage

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syes.mgalery.R
import com.syes.mgalery.designsystem.theme.VeilTheme
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.model.TagWithCount
import com.syes.mgalery.feature.tags.TagNameDialog
import com.syes.mgalery.keys.manage.PrivateTagsContract.Dialog
import com.syes.mgalery.keys.manage.PrivateTagsContract.Intent
import com.syes.mgalery.keys.manage.PrivateTagsContract.State

@Composable
fun PrivateTagsRoute(
    modifier: Modifier = Modifier,
    viewModel: PrivateTagsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    PrivateTagsScreen(state = state, onIntent = viewModel::onIntent, modifier = modifier)
}

/** "New private tag", then every private tag with its count, rename and delete. */
@Composable
fun PrivateTagsScreen(state: State, onIntent: (Intent) -> Unit, modifier: Modifier = Modifier) {
    LazyColumn(modifier.fillMaxSize()) {
        item(key = "new") {
            ListItem(
                headlineContent = { Text(stringResource(R.string.private_tags_new)) },
                leadingContent = { Icon(Icons.Outlined.Add, contentDescription = null) },
                modifier = Modifier.clickable(role = Role.Button) {
                    onIntent(Intent.CreateClicked)
                },
            )
        }
        items(state.tags, key = { it.tag.id }) { item -> PrivateTagRow(item, onIntent) }
    }
    when (val dialog = state.dialog) {
        is Dialog.Create -> TagNameDialog(
            title = stringResource(R.string.private_tags_new),
            initialName = dialog.name,
            textKey = "create",
            error = dialog.error,
            confirmLabel = stringResource(R.string.private_tags_create),
            onNameChange = { onIntent(Intent.NameChanged(it)) },
            onConfirm = { onIntent(Intent.NameConfirmed) },
            onDismiss = { onIntent(Intent.DialogDismissed) },
        )

        is Dialog.Rename -> TagNameDialog(
            title = stringResource(R.string.tags_rename_title),
            initialName = dialog.name,
            textKey = dialog.tag.id,
            error = dialog.error,
            confirmLabel = stringResource(R.string.tags_save),
            onNameChange = { onIntent(Intent.NameChanged(it)) },
            onConfirm = { onIntent(Intent.NameConfirmed) },
            onDismiss = { onIntent(Intent.DialogDismissed) },
        )

        is Dialog.Delete -> DeleteDialog(dialog, onIntent)

        null -> Unit
    }
}

@Composable
private fun PrivateTagRow(item: TagWithCount, onIntent: (Intent) -> Unit) {
    ListItem(
        headlineContent = {
            Text(item.tag.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        supportingContent = {
            Text(pluralStringResource(R.plurals.album_count, item.count, item.count))
        },
        leadingContent = { Icon(Icons.Outlined.Lock, contentDescription = null) },
        trailingContent = if (item.tag.isBuiltIn) {
            null
        } else {
            {
                Row {
                    IconButton(onClick = { onIntent(Intent.RenameClicked(item.tag)) }) {
                        Icon(
                            Icons.Outlined.Edit,
                            contentDescription =
                                stringResource(R.string.tags_rename_named, item.tag.name),
                        )
                    }
                    IconButton(onClick = { onIntent(Intent.DeleteClicked(item)) }) {
                        Icon(
                            Icons.Outlined.Delete,
                            contentDescription =
                                stringResource(R.string.tags_delete_named, item.tag.name),
                        )
                    }
                }
            }
        },
    )
}

@Composable
private fun DeleteDialog(dialog: Dialog.Delete, onIntent: (Intent) -> Unit) {
    AlertDialog(
        onDismissRequest = { onIntent(Intent.DialogDismissed) },
        title = { Text(stringResource(R.string.tags_delete_title, dialog.tag.name)) },
        text = {
            Column {
                Text(
                    pluralStringResource(
                        R.plurals.private_tags_delete_body,
                        dialog.count,
                        dialog.count,
                    ),
                )
                val restored = dialog.restoredFromVault ?: 0
                if (restored > 0) {
                    Spacer(Modifier.height(8.dp))
                    // Read out when it appears: it is the part with consequences.
                    Text(
                        pluralStringResource(
                            R.plurals.private_tags_delete_vault_body,
                            restored,
                            restored,
                        ),
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onIntent(Intent.DeleteConfirmed) },
                // Until the vault count is known the user cannot see what Delete does.
                enabled = dialog.restoredFromVault != null,
            ) {
                Text(stringResource(R.string.action_delete))
            }
        },
        dismissButton = {
            TextButton(onClick = { onIntent(Intent.DialogDismissed) }) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

@PreviewLightDark
@Composable
private fun PrivateTagsPreview() {
    val tags = listOf(
        TagWithCount(Tag(2, "Ana", isPrivate = true, isBuiltIn = false), 12),
        TagWithCount(Tag(1, "Private", isPrivate = true, isBuiltIn = true), 0),
    )
    VeilTheme {
        Surface { PrivateTagsScreen(state = State(loaded = true, tags = tags), onIntent = {}) }
    }
}
