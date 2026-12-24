package com.kiktor.v2whitelist.desktop.ui.theme

import com.kiktor.v2whitelist.core.model.theme.AppVisualTheme

/**
 * Central registry mapping [AppVisualTheme] values to their Desktop [DesktopThemeSpec].
 * Falls back safely to [ClassicDesktopThemeSpec] for any unregistered theme.
 */
object DesktopThemeRegistry {
    private val specs: Map<AppVisualTheme, DesktopThemeSpec> = linkedMapOf(
        AppVisualTheme.CLASSIC to ClassicDesktopThemeSpec
    )

    fun get(theme: AppVisualTheme): DesktopThemeSpec = specs[theme] ?: ClassicDesktopThemeSpec

    fun availableThemes(): List<AppVisualTheme> = specs.keys.toList()
}
