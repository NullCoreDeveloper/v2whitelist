package com.kiktor.v2whitelist.ui.theme

import com.kiktor.v2whitelist.R
import com.kiktor.v2whitelist.core.model.theme.AppVisualTheme

/**
 * Default theme preserving the existing UI appearance 1-to-1.
 */
object ClassicThemeSpec : AppThemeSpec {
    override val theme: AppVisualTheme = AppVisualTheme.CLASSIC
    override val titleRes: Int = R.string.visual_theme_classic
}
