package com.kiktor.v2whitelist.ui.theme

import com.kiktor.v2whitelist.core.model.theme.AppVisualTheme
import com.kiktor.v2whitelist.ui.theme.specs.BubbleThemeSpec
import com.kiktor.v2whitelist.ui.theme.specs.CasinoThemeSpec
import com.kiktor.v2whitelist.ui.theme.specs.CyberpunkThemeSpec
import com.kiktor.v2whitelist.ui.theme.specs.MedievalThemeSpec
import com.kiktor.v2whitelist.ui.theme.specs.NewYearThemeSpec
import com.kiktor.v2whitelist.ui.theme.specs.NothingThemeSpec
import com.kiktor.v2whitelist.ui.theme.specs.SoulsThemeSpec
import com.kiktor.v2whitelist.ui.theme.specs.SpaceThemeSpec
import com.kiktor.v2whitelist.ui.theme.specs.StalkerThemeSpec

/**
 * Central registry mapping [AppVisualTheme] values to their Android [AppThemeSpec].
 * Falls back safely to [ClassicThemeSpec] for any theme that is not registered yet.
 */
object ThemeRegistry {
    private val specs: Map<AppVisualTheme, AppThemeSpec> = linkedMapOf(
        AppVisualTheme.CLASSIC to ClassicThemeSpec,
        AppVisualTheme.NEW_YEAR to NewYearThemeSpec,
        AppVisualTheme.MEDIEVAL to MedievalThemeSpec,
        AppVisualTheme.NOTHING to NothingThemeSpec,
        AppVisualTheme.SOULS to SoulsThemeSpec,
        AppVisualTheme.CYBERPUNK to CyberpunkThemeSpec,
        AppVisualTheme.STALKER to StalkerThemeSpec,
        AppVisualTheme.BUBBLE to BubbleThemeSpec,
        AppVisualTheme.CASINO to CasinoThemeSpec,
        AppVisualTheme.SPACE to SpaceThemeSpec
    )

    fun get(theme: AppVisualTheme): AppThemeSpec = specs[theme] ?: ClassicThemeSpec

    fun isImplemented(theme: AppVisualTheme): Boolean = specs.containsKey(theme)

    fun availableThemes(): List<AppVisualTheme> = specs.keys.toList()
}
