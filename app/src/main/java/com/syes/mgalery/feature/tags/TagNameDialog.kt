package com.syes.mgalery.feature.tags

import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import com.syes.mgalery.R
import com.syes.mgalery.domain.model.TagNameError

/**
 * A tag-name dialog (create or rename) with an inline error (spec §7). The field owns its text:
 * echoing it back from the ViewModel's state can drop or reorder characters, so [onNameChange]
 * hears every change instead. [textKey] names what is edited, so the text survives rotation.
 */
@Composable
fun TagNameDialog(
    title: String,
    initialName: String,
    textKey: Any,
    error: TagNameError?,
    confirmLabel: String,
    onNameChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            var text by rememberSaveable(textKey) { mutableStateOf(initialName) }
            val focusRequester = remember { FocusRequester() }
            LaunchedEffect(focusRequester) { focusRequester.requestFocus() }
            OutlinedTextField(
                value = text,
                onValueChange = {
                    text = it
                    onNameChange(it)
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
                keyboardActions = KeyboardActions(onDone = { onConfirm() }),
                modifier = Modifier.focusRequester(focusRequester),
            )
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirmLabel) } },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}
