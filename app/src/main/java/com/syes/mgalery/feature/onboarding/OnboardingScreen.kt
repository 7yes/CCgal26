package com.syes.mgalery.feature.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syes.mgalery.R
import com.syes.mgalery.core.mvi.CollectEffects
import com.syes.mgalery.core.permission.rememberMediaPermissionLauncher
import com.syes.mgalery.core.system.openAppSettings
import com.syes.mgalery.core.system.openManageMediaSettings
import com.syes.mgalery.designsystem.theme.VeilTheme
import com.syes.mgalery.feature.onboarding.OnboardingContract.Effect
import com.syes.mgalery.feature.onboarding.OnboardingContract.Intent
import com.syes.mgalery.feature.onboarding.OnboardingContract.State
import com.syes.mgalery.feature.onboarding.OnboardingContract.Step

@Composable
fun OnboardingRoute(onFinished: () -> Unit, viewModel: OnboardingViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val requestPhotos = rememberMediaPermissionLauncher { permanentlyDenied ->
        viewModel.onIntent(Intent.PhotosPermissionResult(permanentlyDenied))
    }
    LifecycleResumeEffect(viewModel) {
        viewModel.onIntent(Intent.Resumed)
        onPauseOrDispose { }
    }
    CollectEffects(viewModel.effects) { effect ->
        when (effect) {
            Effect.RequestPhotosPermission -> requestPhotos()
            Effect.OpenAppSettings -> context.openAppSettings()
            Effect.OpenMediaManagementSettings -> context.openManageMediaSettings()
            Effect.Finished -> onFinished()
        }
    }
    OnboardingScreen(state = state, onIntent = viewModel::onIntent)
}

@Composable
fun OnboardingScreen(state: State, onIntent: (Intent) -> Unit, modifier: Modifier = Modifier) {
    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .heightIn(min = maxHeight)
                    .padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                when (state.step) {
                    Step.PHOTOS -> OnboardingStep(
                        icon = Icons.Outlined.PhotoLibrary,
                        title = stringResource(R.string.onboarding_photos_title),
                        body = stringResource(
                            if (state.photosDenied) {
                                R.string.onboarding_photos_denied
                            } else {
                                R.string.onboarding_photos_body
                            },
                        ),
                        primary = stringResource(
                            if (state.permanentlyDenied) {
                                R.string.action_open_settings
                            } else {
                                R.string.onboarding_photos_allow
                            },
                        ),
                        onPrimary = { onIntent(Intent.AllowPhotosClicked) },
                    )

                    Step.MEDIA_MANAGEMENT -> OnboardingStep(
                        icon = Icons.Outlined.DeleteSweep,
                        title = stringResource(R.string.onboarding_media_title),
                        body = stringResource(R.string.onboarding_media_body),
                        primary = stringResource(R.string.onboarding_media_allow),
                        onPrimary = { onIntent(Intent.AllowMediaManagementClicked) },
                        secondary = stringResource(R.string.onboarding_media_skip),
                        onSecondary = { onIntent(Intent.SkipMediaManagementClicked) },
                    )
                }
            }
        }
    }
}

@Composable
private fun OnboardingStep(
    icon: ImageVector,
    title: String,
    body: String,
    primary: String,
    onPrimary: () -> Unit,
    secondary: String? = null,
    onSecondary: () -> Unit = {},
) {
    Icon(
        icon,
        contentDescription = null,
        modifier = Modifier.size(72.dp),
        tint = MaterialTheme.colorScheme.primary,
    )
    Spacer(Modifier.height(24.dp))
    Text(title, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
    Spacer(Modifier.height(12.dp))
    Text(
        body,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
    Spacer(Modifier.height(32.dp))
    Button(onClick = onPrimary, modifier = Modifier.fillMaxWidth()) { Text(primary) }
    if (secondary != null) {
        TextButton(onClick = onSecondary, modifier = Modifier.fillMaxWidth()) { Text(secondary) }
    }
}

@PreviewLightDark
@Composable
private fun OnboardingPhotosPreview() {
    VeilTheme { OnboardingScreen(state = State(), onIntent = {}) }
}

@PreviewLightDark
@Composable
private fun OnboardingMediaPreview() {
    VeilTheme { OnboardingScreen(state = State(step = Step.MEDIA_MANAGEMENT), onIntent = {}) }
}
