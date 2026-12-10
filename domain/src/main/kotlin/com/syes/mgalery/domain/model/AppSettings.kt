package com.syes.mgalery.domain.model

import com.syes.mgalery.domain.policy.GridColumns

enum class ThemeMode { SYSTEM, LIGHT, DARK }

data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = false,
    val gridColumns: Int = GridColumns.DEFAULT,
    val onboardingDone: Boolean = false,
)
