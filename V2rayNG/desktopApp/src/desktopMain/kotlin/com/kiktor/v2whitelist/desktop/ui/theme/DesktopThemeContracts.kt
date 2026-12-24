package com.kiktor.v2whitelist.desktop.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import com.kiktor.v2whitelist.core.model.theme.AppVisualTheme
import com.kiktor.v2whitelist.core.model.theme.ConnectVisualState
import com.kiktor.v2whitelist.desktop.ui.i18n.AppStrings

/**
 * Self-contained specification for a visual theme on Desktop (Jetpack Compose).
 * Mirrors Android's AppThemeSpec and shares [AppVisualTheme] / [ConnectVisualState] from :core:model.
 */
interface DesktopThemeSpec {
    val theme: AppVisualTheme
    fun title(strings: AppStrings): String
    val colorScheme: ColorScheme?
        get() = null
    val fontFamily: FontFamily?
        get() = null
    val usesCustomBackdrop: Boolean
        get() = false
    val usesCustomHero: Boolean
        get() = false
    val statusCardAlpha: Float
        get() = 1f

    @Composable
    fun Backdrop(state: ConnectVisualState, modifier: Modifier) {}

    @Composable
    fun HeroButton(
        state: ConnectVisualState,
        label: String,
        enabled: Boolean,
        onClick: () -> Unit,
        modifier: Modifier
    ) {}
}
