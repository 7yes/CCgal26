package com.syes.mgalery.keys.gate

import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.PreviewLightDark
import com.syes.mgalery.R
import com.syes.mgalery.core.system.openSecuritySettings
import com.syes.mgalery.designsystem.component.VeilPlaceholder
import com.syes.mgalery.designsystem.theme.VeilTheme
import com.syes.mgalery.keys.gate.KeysGateContract.Gate
import com.syes.mgalery.keys.gate.KeysGateContract.Intent
import com.syes.mgalery.keys.gate.KeysGateContract.State

/** What Veil Keys shows while locked: Unlock, or why it can't (no screen lock). */
@Composable
fun KeysGateScreen(state: State, onIntent: (Intent) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val noScreenLock = state.gate == Gate.NO_SCREEN_LOCK
    VeilPlaceholder(
        title = stringResource(
            if (noScreenLock) R.string.no_screen_lock else R.string.keys_locked_title,
        ),
        subtitle = state.error ?: stringResource(
            if (noScreenLock) R.string.no_screen_lock_body else R.string.keys_locked_body,
        ),
        modifier = modifier,
        markRes = R.drawable.ic_keys_foreground,
    ) {
        if (noScreenLock) {
            Button(onClick = { context.openSecuritySettings() }) {
                Text(stringResource(R.string.action_open_security_settings))
            }
        } else {
            Button(onClick = { onIntent(Intent.UnlockClicked) }) {
                Text(stringResource(R.string.keys_unlock))
            }
        }
    }
}

@PreviewLightDark
@Composable
private fun KeysGatePreview() {
    VeilTheme { KeysGateScreen(state = State(), onIntent = {}) }
}
