package com.syes.mgalery.core.privacy

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * True while a private photo must never be drawn (Veil locked), even from a page loaded before
 * the lock. `MainActivity` provides Veil's lock; Veil Keys provides false. Safe default: true.
 */
val LocalHidePrivate = compositionLocalOf { true }

/**
 * Called right before the app hands the screen to another app (Sharesheet, Open in Maps). Veil
 * locks there (spec §3.4); Veil Keys relocks in `onStop` anyway, so it keeps the default no-op.
 */
val LocalOnLeavingApp = staticCompositionLocalOf<() -> Unit> { {} }
