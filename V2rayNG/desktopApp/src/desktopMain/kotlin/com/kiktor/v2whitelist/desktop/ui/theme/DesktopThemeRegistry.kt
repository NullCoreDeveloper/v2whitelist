package com.kiktor.v2whitelist.desktop.ui.theme

import com.kiktor.v2whitelist.core.model.theme.AppVisualTheme
import com.kiktor.v2whitelist.desktop.ui.theme.specs.CyberpunkDesktopThemeSpec
import com.kiktor.v2whitelist.desktop.ui.theme.specs.MedievalDesktopThemeSpec
import com.kiktor.v2whitelist.desktop.ui.theme.specs.NewYearDesktopThemeSpec
import com.kiktor.v2whitelist.desktop.ui.theme.specs.NothingDesktopThemeSpec
import com.kiktor.v2whitelist.desktop.ui.theme.specs.SoulsDesktopThemeSpec

/**
 * Central registry mapping [AppVisualTheme] values to their Desktop [DesktopThemeSpec].
 * Falls back safely to [ClassicDesktopThemeSpec] for any unregistered theme.
 */
object DesktopThemeRegistry {
    private val specs: Map<AppVisualTheme, DesktopThemeSpec> = linkedMapOf(
        AppVisualTheme.CLASSIC to ClassicDesktopThemeSpec,
        AppVisualTheme.NEW_YEAR to NewYearDesktopThemeSpec,
        AppVisualTheme.MEDIEVAL to MedievalDesktopThemeSpec,
        AppVisualTheme.NOTHING to NothingDesktopThemeSpec,
        AppVisualTheme.SOULS to SoulsDesktopThemeSpec,
        AppVisualTheme.CYBERPUNK to CyberpunkDesktopThemeSpec
    )

    fun get(theme: AppVisualTheme): DesktopThemeSpec = specs[theme] ?: ClassicDesktopThemeSpec

    fun availableThemes(): List<AppVisualTheme> = specs.keys.toList()
}
