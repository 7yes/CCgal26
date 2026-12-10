package com.syes.mgalery.feature.bin

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.PagingData
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import com.syes.mgalery.R
import com.syes.mgalery.core.consent.rememberConsentLauncher
import com.syes.mgalery.core.mvi.CollectEffects
import com.syes.mgalery.core.paging.isLoadedEmpty
import com.syes.mgalery.core.trash.rememberTrashMessages
import com.syes.mgalery.designsystem.component.BackButton
import com.syes.mgalery.designsystem.component.EmptyState
import com.syes.mgalery.designsystem.component.SelectionTopBar
import com.syes.mgalery.designsystem.theme.VeilTheme
import com.syes.mgalery.feature.bin.BinContract.Confirm
import com.syes.mgalery.feature.bin.BinContract.Effect
import com.syes.mgalery.feature.bin.BinContract.Intent
import com.syes.mgalery.feature.bin.BinContract.State
import com.syes.mgalery.feature.grid.PhotoGrid
import com.syes.mgalery.feature.grid.TimelineItem
import com.syes.mgalery.feature.grid.previewPhoto
import kotlinx.coroutines.flow.flowOf

@Composable
fun BinRoute(onBack: () -> Unit, viewModel: BinViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val photos = viewModel.photos.collectAsLazyPagingItems()
    val snackbarHostState = remember { SnackbarHostState() }
    val showMessage = rememberTrashMessages(snackbarHostState)
    val launchConsent = rememberConsentLauncher { granted ->
        viewModel.onIntent(Intent.ConsentResult(granted))
    }
    CollectEffects(viewModel.effects) { effect ->
        when (effect) {
            is Effect.LaunchConsent -> launchConsent(effect.request)
            is Effect.ShowMessage -> showMessage(effect.message)
        }
    }
    BinScreen(
        state = state,
        photos = photos,
        onIntent = viewModel::onIntent,
        onBack = onBack,
        snackbarHostState = snackbarHostState,
    )
}

/**
 * Spec §6.3: hint "Emptied when you leave Veil", tap or long-press + drag to select, then Restore
 * or Delete forever; Restore all and Empty bin in the top bar.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BinScreen(
    state: State,
    photos: LazyPagingItems<TimelineItem>,
    onIntent: (Intent) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    BackHandler(enabled = state.selecting) { onIntent(Intent.ClearSelection) }
    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            // Both bars share scrollBehavior: the swap keeps the height, the grid doesn't move.
            if (state.selecting) {
                SelectionTopBar(
                    count = state.selection.size,
                    onClear = { onIntent(Intent.ClearSelection) },
                    scrollBehavior = scrollBehavior,
                ) {
                    IconButton(onClick = { onIntent(Intent.RestoreSelected) }) {
                        Icon(
                            Icons.Outlined.RestoreFromTrash,
                            contentDescription = stringResource(R.string.bin_restore),
                        )
                    }
                    IconButton(onClick = { onIntent(Intent.DeleteSelected) }) {
                        Icon(
                            Icons.Outlined.DeleteForever,
                            contentDescription = stringResource(R.string.bin_delete_forever),
                        )
                    }
                }
            } else {
                LargeTopAppBar(
                    title = { Text(stringResource(R.string.bin_title)) },
                    navigationIcon = { BackButton(onClick = onBack) },
                    actions = {
                        if (photos.itemCount > 0) {
                            TextButton(onClick = { onIntent(Intent.RestoreAll) }) {
                                Text(stringResource(R.string.bin_restore_all))
                            }
                            TextButton(onClick = { onIntent(Intent.EmptyBin) }) {
                                Text(stringResource(R.string.bin_empty_bin))
                            }
                        }
                    },
                    scrollBehavior = scrollBehavior,
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(Modifier.padding(padding)) {
            Text(
                stringResource(R.string.bin_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            if (photos.isLoadedEmpty) {
                EmptyState(icon = Icons.Outlined.Delete, title = stringResource(R.string.bin_empty))
            } else {
                PhotoGrid(
                    items = photos,
                    columns = state.columns,
                    onColumnsChange = { onIntent(Intent.ColumnsChanged(it)) },
                    onPhotoClick = { onIntent(Intent.PhotoClicked(it.id)) },
                    selection = state.selection,
                    onSelectionChange = { onIntent(Intent.SelectionChanged(it)) },
                    // No viewer in the bin: a tap always selects.
                    tapSelects = true,
                )
            }
        }
    }
    state.confirm?.let { confirm ->
        ConfirmDeleteDialog(
            confirm = confirm,
            onConfirm = { onIntent(Intent.Confirmed) },
            onDismiss = { onIntent(Intent.ConfirmDismissed) },
        )
    }
}

@Composable
private fun ConfirmDeleteDialog(confirm: Confirm, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val title = when (confirm) {
        is Confirm.DeleteSelected ->
            pluralStringResource(R.plurals.bin_confirm_delete_title, confirm.count, confirm.count)

        Confirm.EmptyBin -> stringResource(R.string.bin_confirm_empty_title)
    }
    val action = when (confirm) {
        is Confirm.DeleteSelected -> R.string.bin_delete_forever
        Confirm.EmptyBin -> R.string.bin_confirm_empty
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(stringResource(R.string.bin_confirm_body)) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(action)) } },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@PreviewLightDark
@Composable
private fun BinScreenPreview() {
    val photos = flowOf(
        PagingData.from(
            listOf<TimelineItem>(
                TimelineItem.Photo(previewPhoto(1)),
                TimelineItem.Photo(previewPhoto(2)),
            ),
        ),
    ).collectAsLazyPagingItems()
    VeilTheme { BinScreen(state = State(columns = 3), photos = photos, onIntent = {}, onBack = {}) }
}

@PreviewLightDark
@Composable
private fun BinConfirmPreview() {
    val photos = flowOf(PagingData.from(listOf<TimelineItem>(TimelineItem.Photo(previewPhoto(1)))))
        .collectAsLazyPagingItems()
    VeilTheme {
        BinScreen(
            state = State(columns = 3, confirm = Confirm.EmptyBin),
            photos = photos,
            onIntent = {},
            onBack = {},
        )
    }
}
