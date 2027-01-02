package com.syes.mgalery.keys.reveal

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syes.mgalery.R
import com.syes.mgalery.designsystem.theme.VeilTheme
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.keys.reveal.RevealContract.Intent
import com.syes.mgalery.keys.reveal.RevealContract.Row
import com.syes.mgalery.keys.reveal.RevealContract.State

@Composable
fun RevealRoute(modifier: Modifier = Modifier, viewModel: RevealViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    RevealScreen(state = state, onIntent = viewModel::onIntent, modifier = modifier)
}

/** Spec §3.5 Show in Veil: the strict rule in one sentence, then a switch per private tag. */
@Composable
fun RevealScreen(state: State, onIntent: (Intent) -> Unit, modifier: Modifier = Modifier) {
    LazyColumn(modifier.fillMaxSize()) {
        item(key = "hint") {
            Text(
                stringResource(R.string.keys_reveal_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
        items(state.rows, key = { it.tag.id }) { row ->
            // The whole row is the switch (TalkBack: "Ana, switch, on").
            ListItem(
                headlineContent = {
                    Text(row.tag.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                leadingContent = { Icon(Icons.Outlined.Lock, contentDescription = null) },
                trailingContent = { Switch(checked = row.shown, onCheckedChange = null) },
                modifier = Modifier.toggleable(
                    value = row.shown,
                    role = Role.Switch,
                    onValueChange = { onIntent(Intent.ShownChanged(row.tag.id, it)) },
                ),
            )
        }
    }
}

@PreviewLightDark
@Composable
private fun RevealScreenPreview() {
    val rows = listOf(
        Row(Tag(2, "Ana", isPrivate = true, isBuiltIn = false), shown = true),
        Row(Tag(1, "Private", isPrivate = true, isBuiltIn = true), shown = false),
    )
    VeilTheme {
        Surface { RevealScreen(state = State(loaded = true, rows = rows), onIntent = {}) }
    }
}
