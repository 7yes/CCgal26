package com.syes.mgalery.feature.tags

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemColors
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syes.mgalery.R
import com.syes.mgalery.core.mvi.CollectEffects
import com.syes.mgalery.core.privacy.PrivacyMode
import com.syes.mgalery.designsystem.theme.VeilTheme
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.model.TagCheck
import com.syes.mgalery.domain.model.TagNameError
import com.syes.mgalery.feature.tags.TagPickerContract.Effect
import com.syes.mgalery.feature.tags.TagPickerContract.Intent
import com.syes.mgalery.feature.tags.TagPickerContract.Row
import com.syes.mgalery.feature.tags.TagPickerContract.State

/** Content of the Tag picker sheet entries (the sheet comes from `BottomSheetSceneStrategy`). */
@Composable
fun TagPickerRoute(
    mediaIds: List<Long>,
    mode: PrivacyMode,
    onClose: () -> Unit,
    viewModel: TagPickerViewModel = hiltViewModel<TagPickerViewModel, TagPickerViewModel.Factory> {
        it.create(mediaIds, mode)
    },
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    CollectEffects(viewModel.effects) { effect ->
        when (effect) {
            Effect.Close -> onClose()
        }
    }
    TagPickerContent(state = state, onIntent = viewModel::onIntent)
}

/** Title, a find-or-create field with inline errors, then "Create …" and the tri-state rows. */
@Composable
fun TagPickerContent(state: State, onIntent: (Intent) -> Unit, modifier: Modifier = Modifier) {
    // The sheet is its own window: imePadding keeps the field and the list above the keyboard.
    Column(modifier.fillMaxWidth().imePadding().padding(bottom = 16.dp)) {
        Text(
            pluralStringResource(R.plurals.tag_picker_title, state.mediaCount, state.mediaCount),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        )
        val error = state.error
        // The field owns its text: echoing it back from the ViewModel's state can drop or
        // reorder characters (fast typing, composing keyboards). The ViewModel hears every
        // change; only its own clearing, after a create, comes back.
        var text by rememberSaveable { mutableStateOf(state.query) }
        LaunchedEffect(state.query) {
            if (state.query.isEmpty() && text.isNotEmpty()) text = ""
        }
        OutlinedTextField(
            value = text,
            onValueChange = {
                text = it
                onIntent(Intent.QueryChanged(it))
            },
            label = { Text(stringResource(R.string.tag_picker_field)) },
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
            keyboardActions = KeyboardActions(
                onDone = {
                    if (state.newName != null) {
                        onIntent(Intent.CreateClicked)
                    } else {
                        // Nothing to create: Done just hides the keyboard.
                        defaultKeyboardAction(ImeAction.Done)
                    }
                },
            ),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
        )
        if (state.loaded && !state.hasTags && state.newName == null) {
            Text(
                stringResource(R.string.tag_picker_no_tags),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
            )
        }
        // The sheet's surface shows through (ListItem would paint its own container).
        val rowColors = ListItemDefaults.colors(containerColor = Color.Transparent)
        LazyColumn(Modifier.fillMaxWidth()) {
            val newName = state.newName
            if (newName != null) {
                item(key = "create") {
                    ListItem(
                        headlineContent = {
                            Text(stringResource(R.string.tag_picker_create, newName))
                        },
                        leadingContent = { Icon(Icons.Outlined.Add, contentDescription = null) },
                        colors = rowColors,
                        modifier = Modifier.clickable(role = Role.Button) {
                            onIntent(Intent.CreateClicked)
                        },
                    )
                }
            }
            items(state.rows, key = { it.tag.id }) { row ->
                TagRow(row, rowColors, onClick = { onIntent(Intent.TagClicked(row)) })
            }
        }
    }
}

/** ☑ all, ▣ some, ☐ none of the photos; the whole row toggles (TalkBack: a checkbox). */
@Composable
private fun TagRow(row: Row, colors: ListItemColors, onClick: () -> Unit) {
    val toggleState = when (row.check) {
        TagCheck.ALL -> ToggleableState.On
        TagCheck.SOME -> ToggleableState.Indeterminate
        TagCheck.NONE -> ToggleableState.Off
    }
    ListItem(
        headlineContent = { Text(row.tag.name) },
        leadingContent = { TriStateCheckbox(state = toggleState, onClick = null) },
        trailingContent = if (row.tag.isPrivate) {
            {
                Icon(
                    Icons.Outlined.Lock,
                    contentDescription = stringResource(R.string.private_badge),
                )
            }
        } else {
            null
        },
        colors = colors,
        modifier = Modifier.triStateToggleable(
            state = toggleState,
            role = Role.Checkbox,
            onClick = onClick,
        ),
    )
}

@PreviewLightDark
@Composable
private fun TagPickerPreview() {
    val rows = listOf(
        Row(Tag(2, "Beach", isPrivate = false, isBuiltIn = false), TagCheck.ALL),
        Row(Tag(3, "Birthday", isPrivate = false, isBuiltIn = false), TagCheck.SOME),
        Row(Tag(4, "Dogs", isPrivate = false, isBuiltIn = false), TagCheck.NONE),
    )
    VeilTheme {
        Surface {
            TagPickerContent(
                state = State(mediaCount = 3, rows = rows, loaded = true, hasTags = true),
                onIntent = {},
            )
        }
    }
}

@PreviewLightDark
@Composable
private fun TagPickerErrorPreview() {
    VeilTheme {
        Surface {
            TagPickerContent(
                state = State(
                    mediaCount = 1,
                    query = "private",
                    loaded = true,
                    newName = "private",
                    error = TagNameError.DUPLICATE,
                ),
                onIntent = {},
            )
        }
    }
}
