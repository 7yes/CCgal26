package com.syes.mgalery.core.ui

import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syes.mgalery.AppShellViewModel
import com.syes.mgalery.core.trash.AutoEmptyEffect
import com.syes.mgalery.designsystem.theme.VeilTheme
import com.syes.mgalery.designsystem.theme.isDark
import com.syes.mgalery.domain.model.AppSettings

/**
 * Shared `setContent` for Veil and Veil Keys: edge-to-edge, the user's theme preference,
 * and system-bar icon contrast that follows the app theme (not just the system one).
 * Content is composed only once settings are loaded (the splash covers the gap).
 * Also launches the on-open auto-empty request.
 */
fun ComponentActivity.setVeilContent(
    shellViewModel: AppShellViewModel,
    content: @Composable (AppSettings) -> Unit,
) {
    enableEdgeToEdge()
    setContent {
        val settings by shellViewModel.settings.collectAsStateWithLifecycle()
        settings?.let { loaded ->
            val dark = loaded.themeMode.isDark()
            DisposableEffect(dark) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) {
                        dark
                    },
                    navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) {
                        dark
                    },
                )
                onDispose {}
            }
            VeilTheme(darkTheme = dark, dynamicColor = loaded.dynamicColor) {
                AutoEmptyEffect(shellViewModel)
                content(loaded)
            }
        }
    }
}
