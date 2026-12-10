package com.syes.mgalery.designsystem.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.syes.mgalery.domain.model.ThemeMode

/** Resolves the user's theme preference against the system setting. */
@Composable
fun ThemeMode.isDark(): Boolean = when (this) {
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
}

/**
 * Veil theme: hand-tuned indigo/violet light and dark palettes,
 * or Material You colors from the wallpaper when [dynamicColor] is on.
 */
@Composable
fun VeilTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colorScheme = remember(darkTheme, dynamicColor, context) {
        when {
            dynamicColor && darkTheme -> dynamicDarkColorScheme(context)
            dynamicColor -> dynamicLightColorScheme(context)
            darkTheme -> VeilDarkColors
            else -> VeilLightColors
        }
    }
    MaterialTheme(
        colorScheme = colorScheme,
        typography = VeilTypography,
        shapes = VeilShapes,
        content = content,
    )
}
