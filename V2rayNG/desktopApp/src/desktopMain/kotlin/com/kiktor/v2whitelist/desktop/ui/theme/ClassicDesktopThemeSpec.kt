package com.kiktor.v2whitelist.desktop.ui.theme

import com.kiktor.v2whitelist.core.model.theme.AppVisualTheme
import com.kiktor.v2whitelist.desktop.ui.i18n.AppStrings

/**
 * Default Desktop theme preserving the existing UI appearance 1-to-1.
 */
object ClassicDesktopThemeSpec : DesktopThemeSpec {
    override val theme: AppVisualTheme = AppVisualTheme.CLASSIC
    override fun title(strings: AppStrings): String = strings.visualThemeClassic
}
