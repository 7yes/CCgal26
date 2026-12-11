package com.syes.mgalery.feature.tags

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.LocalOffer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syes.mgalery.R
import com.syes.mgalery.designsystem.component.BackButton
import com.syes.mgalery.designsystem.component.EmptyState
import com.syes.mgalery.designsystem.theme.VeilTheme
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.model.TagNameError
import com.syes.mgalery.domain.model.TagWithCount
import com.syes.mgalery.feature.tags.TagManagerContract.Dialog
import com.syes.mgalery.feature.tags.TagManagerContract.Intent
import com.syes.mgalery.feature.tags.TagManagerContract.State

@Composable
fun TagManagerRoute(onBack: () -> Unit, viewModel: TagManagerViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    TagManagerScreen(state = state, onIntent = viewModel::onIntent, onBack = onBack)
}

/** Spec §6.3: regular tags with their photo counts; rename and delete (never a built-in tag). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TagManagerScreen(
    state: State,
    onIntent: (Intent) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(
                title = { Text(stringResource(R.string.tags_title)) },
                navigationIcon = { BackButton(onClick = onBack) },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { padding ->
        when {
            !state.loaded -> Unit

            state.tags.isEmpty() -> EmptyState(
                icon = Icons.Outlined.LocalOffer,
                title = stringResource(R.string.tags_empty),
                message = stringResource(R.string.tags_empty_body),
                modifier = Modifier.padding(padding),
            )

            else -> LazyColumn(contentPadding = padding, modifier = Modifier.fillMaxSize()) {
                items(state.tags, key = { it.tag.id }) { item -> TagManagerRow(item, onIntent) }
            }
        }
    }
    when (val dialog = state.dialog) {
        is Dialog.Rename -> RenameDialog(dialog, onIntent)
        is Dialog.Delete -> DeleteDialog(dialog, onIntent)
        null -> Unit
    }
}

@Composable
private fun TagManagerRow(item: TagWithCount, onIntent: (Intent) -> Unit) {
    ListItem(
        headlineContent = { Text(item.tag.name) },
        supportingContent = {
            Text(pluralStringResource(R.plurals.album_count, item.count, item.count))
        },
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
private fun RenameDialog(dialog: Dialog.Rename, onIntent: (Intent) -> Unit) {
    val error = dialog.error
    AlertDialog(
        onDismissRequest = { onIntent(Intent.DialogDismissed) },
        title = { Text(stringResource(R.string.tags_rename_title)) },
        text = {
            // The field owns its text (echoing it back from the ViewModel's state can drop or
            // reorder characters); the ViewModel hears every change.
            var text by rememberSaveable(dialog.tag.id) { mutableStateOf(dialog.name) }
            val focusRequester = remember { FocusRequester() }
            LaunchedEffect(focusRequester) { focusRequester.requestFocus() }
            OutlinedTextField(
                value = text,
                onValueChange = {
                    text = it
                    onIntent(Intent.NameChanged(it))
                },
                label = { Text(stringResource(R.string.tags_name_label)) },
                singleLine = true,
                isError = error != null,
                supportingText = if (error != null) {
                    { Text(tagNameErrorText(error)) }
                } else {
                    null
                },
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { onIntent(Intent.RenameConfirmed) }),
                modifier = Modifier.focusRequester(focusRequester),
            )
        },
        confirmButton = {
            TextButton(onClick = { onIntent(Intent.RenameConfirmed) }) {
                Text(stringResource(R.string.tags_save))
            }
        },
        dismissButton = {
            TextButton(onClick = { onIntent(Intent.DialogDismissed) }) {
                Text(stringResource(R.string.action_cancel))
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
            Text(pluralStringResource(R.plurals.tags_delete_body, dialog.count, dialog.count))
        },
        confirmButton = {
            TextButton(onClick = { onIntent(Intent.DeleteConfirmed) }) {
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
private fun TagManagerPreview() {
    val tags = listOf(
        TagWithCount(Tag(2, "Beach", isPrivate = false, isBuiltIn = false), 12),
        TagWithCount(Tag(3, "Family", isPrivate = false, isBuiltIn = false), 1),
    )
    VeilTheme {
        TagManagerScreen(
            state = State(loaded = true, tags = tags),
            onIntent = {},
            onBack = {},
        )
    }
}

@PreviewLightDark
@Composable
private fun TagManagerRenamePreview() {
    val beach = Tag(2, "Beach", isPrivate = false, isBuiltIn = false)
    VeilTheme {
        TagManagerScreen(
            state = State(
                loaded = true,
                tags = listOf(TagWithCount(beach, 12)),
                dialog = Dialog.Rename(beach, "Family", TagNameError.DUPLICATE),
            ),
            onIntent = {},
            onBack = {},
        )
    }
}
