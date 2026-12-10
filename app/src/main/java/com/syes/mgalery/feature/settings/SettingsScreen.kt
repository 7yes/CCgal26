package com.syes.mgalery.feature.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syes.mgalery.R
import com.syes.mgalery.core.mvi.CollectEffects
import com.syes.mgalery.core.system.openManageMediaSettings
import com.syes.mgalery.designsystem.component.BackButton
import com.syes.mgalery.designsystem.component.SectionTitle
import com.syes.mgalery.designsystem.theme.VeilTheme
import com.syes.mgalery.domain.model.ThemeMode
import com.syes.mgalery.feature.settings.SettingsContract.Effect
import com.syes.mgalery.feature.settings.SettingsContract.Intent
import com.syes.mgalery.feature.settings.SettingsContract.State

@Composable
fun SettingsRoute(onBack: () -> Unit, viewModel: SettingsViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val versionName = remember(context) {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    }
    LifecycleResumeEffect(viewModel) {
        viewModel.onIntent(Intent.Resumed)
        onPauseOrDispose { }
    }
    CollectEffects(viewModel.effects) { effect ->
        when (effect) {
            Effect.OpenMediaManagementSettings -> context.openManageMediaSettings()
        }
    }
    SettingsScreen(
        state = state,
        versionName = versionName,
        onIntent = viewModel::onIntent,
        onBack = onBack,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    state: State,
    versionName: String,
    onIntent: (Intent) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                navigationIcon = { BackButton(onClick = onBack) },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).verticalScroll(rememberScrollState())) {
            SectionTitle(
                stringResource(R.string.settings_appearance),
                Modifier.padding(horizontal = 16.dp),
            )
            Column(Modifier.selectableGroup()) {
                ThemeMode.entries.forEach { mode ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = state.themeMode == mode,
                                role = Role.RadioButton,
                                onClick = { onIntent(Intent.ThemeSelected(mode)) },
                            )
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = state.themeMode == mode, onClick = null)
                        Spacer(Modifier.width(16.dp))
                        Text(stringResource(mode.label))
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .toggleable(
                        value = state.dynamicColor,
                        role = Role.Switch,
                        onValueChange = { onIntent(Intent.DynamicColorToggled(it)) },
                    )
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.settings_dynamic_color), Modifier.weight(1f))
                Switch(checked = state.dynamicColor, onCheckedChange = null)
            }
            HorizontalDivider()
            SectionTitle(
                stringResource(R.string.settings_media_management),
                Modifier.padding(horizontal = 16.dp),
            )
            Text(
                stringResource(
                    if (state.mediaManagementAllowed) {
                        R.string.settings_media_allowed
                    } else {
                        R.string.settings_media_not_allowed
                    },
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            if (!state.mediaManagementAllowed) {
                Button(
                    onClick = { onIntent(Intent.AllowMediaManagementClicked) },
                    modifier = Modifier.padding(16.dp),
                ) { Text(stringResource(R.string.settings_media_allow)) }
            }
            HorizontalDivider(Modifier.padding(top = 16.dp))
            SectionTitle(
                stringResource(R.string.settings_about),
                Modifier.padding(horizontal = 16.dp),
            )
            Text(
                stringResource(R.string.settings_version, versionName),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            )
        }
    }
}

@get:StringRes
private val ThemeMode.label: Int
    get() = when (this) {
        ThemeMode.SYSTEM -> R.string.settings_theme_system
        ThemeMode.LIGHT -> R.string.settings_theme_light
        ThemeMode.DARK -> R.string.settings_theme_dark
    }

@PreviewLightDark
@Composable
private fun SettingsPreview() {
    VeilTheme { SettingsScreen(state = State(), versionName = "1.0", onIntent = {}, onBack = {}) }
}
