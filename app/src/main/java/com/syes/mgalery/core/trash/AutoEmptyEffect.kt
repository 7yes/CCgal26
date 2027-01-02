package com.syes.mgalery.core.trash

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syes.mgalery.AppShellViewModel
import com.syes.mgalery.core.consent.rememberConsentLauncher

/**
 * Launches the on-open auto-empty request (spec §5.4 step 2) from whichever activity is started:
 * silent with MANAGE_MEDIA, one system dialog otherwise (declining keeps the bin).
 */
@Composable
fun AutoEmptyEffect(shellViewModel: AppShellViewModel) {
    val pending by shellViewModel.autoEmptyRequest.collectAsStateWithLifecycle()
    val launch = rememberConsentLauncher { granted -> shellViewModel.onAutoEmptyResult(granted) }
    LaunchedEffect(pending) {
        if (pending != null) shellViewModel.takeAutoEmptyRequest()?.let(launch)
    }
}
