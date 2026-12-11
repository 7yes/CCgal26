package com.syes.mgalery.designsystem.component

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.syes.mgalery.R

/** Top-bar ⋮ menu (spec §6.2): Recycle bin, Tags (the Tag manager) and Settings. */
@Composable
fun OverflowMenu(onOpenBin: () -> Unit, onOpenTags: () -> Unit, onOpenSettings: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.action_more))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.bin_title)) },
                onClick = {
                    expanded = false
                    onOpenBin()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.action_tags)) },
                onClick = {
                    expanded = false
                    onOpenTags()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.action_settings)) },
                onClick = {
                    expanded = false
                    onOpenSettings()
                },
            )
        }
    }
}
