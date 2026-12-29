package com.syes.mgalery.designsystem.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.HideImage
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import com.syes.mgalery.R
import com.syes.mgalery.designsystem.theme.VeilTheme

/** Icon + one-line message + optional action (spec §6.4 empty states). */
@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    message: String? = null,
    action: String? = null,
    onAction: () -> Unit = {},
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight)
                .padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                icon,
                contentDescription = null,
                modifier = Modifier.size(56.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            if (message != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            if (action != null) {
                Spacer(Modifier.height(24.dp))
                Button(onClick = onAction) { Text(action) }
            }
        }
    }
}

/** Full-screen state when Veil has no photo access (spec §7). */
@Composable
fun NoAccessContent(
    permanentlyDenied: Boolean,
    onGrant: () -> Unit,
    modifier: Modifier = Modifier,
) {
    EmptyState(
        icon = Icons.Outlined.HideImage,
        title = stringResource(R.string.access_none_title),
        message = stringResource(R.string.access_none_body),
        action = stringResource(
            if (permanentlyDenied) R.string.action_open_settings else R.string.access_grant,
        ),
        onAction = onGrant,
        modifier = modifier.safeDrawingPadding(),
    )
}

/** "Veil can only see some photos · Allow all" (spec §5.6). */
@Composable
fun PartialAccessBanner(
    onAllowAll: () -> Unit,
    modifier: Modifier = Modifier,
    permanentlyDenied: Boolean = false,
) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.access_partial),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            val action = if (permanentlyDenied) {
                R.string.action_open_settings
            } else {
                R.string.access_allow_all
            }
            TextButton(onClick = onAllowAll) { Text(stringResource(action)) }
        }
    }
}

/** "N private items are still readable by other apps · Finish securing" (spec D2). */
@Composable
fun FinishSecuringBanner(count: Int, onFinish: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                pluralStringResource(R.plurals.vault_finish_securing_message, count, count),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onFinish) {
                Text(stringResource(R.string.vault_finish_securing_action))
            }
        }
    }
}

/**
 * "Securing 3 items…" / "Restoring 2 items…": what the vault is moving right now. A polite live
 * region, so a screen reader hears the change without being interrupted.
 */
@Composable
fun VaultProgressBanner(securing: Int, restoring: Int, modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The text says it all: the spinner is decoration.
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp).clearAndSetSemantics { },
                strokeWidth = 2.dp,
            )
            Column(
                modifier = Modifier
                    .padding(start = 12.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            ) {
                if (securing > 0) {
                    Text(
                        pluralStringResource(R.plurals.vault_securing, securing, securing),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                if (restoring > 0) {
                    Text(
                        pluralStringResource(R.plurals.vault_restoring, restoring, restoring),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}

/**
 * Private items wait for the photo-location permission: the rationale and the action (the system
 * dialog, or Settings once it will not be shown again).
 */
@Composable
fun LocationAccessBanner(
    count: Int,
    onAllow: () -> Unit,
    modifier: Modifier = Modifier,
    blocked: Boolean = false,
) {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                pluralStringResource(R.plurals.vault_location_message, count, count),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .weight(1f)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
            val action = if (blocked) {
                R.string.action_open_settings
            } else {
                R.string.vault_location_action
            }
            TextButton(onClick = onAllow) { Text(stringResource(action)) }
        }
    }
}

/** Restores that ran out of attempts: the items stay encrypted until the user retries. */
@Composable
fun StalledRestoresBanner(count: Int, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                pluralStringResource(R.plurals.vault_stalled_message, count, count),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .weight(1f)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
            TextButton(onClick = onRetry) { Text(stringResource(R.string.vault_stalled_action)) }
        }
    }
}

@PreviewLightDark
@Composable
private fun VaultProgressBannerPreview() {
    VeilTheme { VaultProgressBanner(securing = 3, restoring = 2) }
}

@PreviewLightDark
@Composable
private fun LocationAccessBannerPreview() {
    VeilTheme { LocationAccessBanner(count = 2, onAllow = {}) }
}

@PreviewLightDark
@Composable
private fun StalledRestoresBannerPreview() {
    VeilTheme { StalledRestoresBanner(count = 1, onRetry = {}) }
}

@PreviewLightDark
@Composable
private fun NoAccessPreview() {
    VeilTheme { Surface { NoAccessContent(permanentlyDenied = false, onGrant = {}) } }
}

@PreviewLightDark
@Composable
private fun PartialAccessBannerPreview() {
    VeilTheme { PartialAccessBanner(onAllowAll = {}) }
}

@PreviewLightDark
@Composable
private fun FinishSecuringBannerPreview() {
    VeilTheme { FinishSecuringBanner(count = 3, onFinish = {}) }
}
