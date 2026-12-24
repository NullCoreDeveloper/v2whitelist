package com.kiktor.v2whitelist.ui.theme

import android.content.Context
import android.graphics.Canvas
import androidx.annotation.StringRes
import androidx.annotation.StyleRes
import com.kiktor.v2whitelist.core.model.theme.AppVisualTheme
import com.kiktor.v2whitelist.core.model.theme.ConnectVisualState
import com.kiktor.v2whitelist.databinding.ActivityMainBinding

/**
 * Renders the animated or static procedural backdrop behind the main screen content.
 */
interface ThemeBackdropRenderer {
    val isAnimated: Boolean get() = true

    fun onSizeChanged(width: Int, height: Int) {}
    fun setState(state: ConnectVisualState) {}
    fun update(dtSec: Float) {}
    fun draw(canvas: Canvas, width: Float, height: Float)
}

/**
 * Renders the central hero scene/button (either replacing the standard button or decorating it).
 */
interface ThemeHeroRenderer {
    val isAnimated: Boolean get() = true
    val replacesStandardButton: Boolean get() = true

    fun onSizeChanged(width: Int, height: Int) {}
    fun setState(state: ConnectVisualState) {}
    fun setButtonLabel(label: String) {}
    fun onPressedChanged(pressed: Boolean) {}
    fun update(dtSec: Float) {}
    fun draw(canvas: Canvas, width: Float, height: Float)
}

/**
 * Self-contained specification for a visual theme on Android.
 * Adding a new theme requires one implementation of this interface and one entry in [ThemeRegistry].
 */
interface AppThemeSpec {
    val theme: AppVisualTheme

    @get:StringRes
    val titleRes: Int

    @get:StyleRes
    val themeOverlayRes: Int?
        get() = null

    val prefersDarkSystemBars: Boolean?
        get() = null

    val usesCustomHero: Boolean
        get() = false

    fun createBackdropRenderer(context: Context): ThemeBackdropRenderer? = null
    fun createHeroRenderer(context: Context): ThemeHeroRenderer? = null
    fun applyMainScreenStyle(
        context: Context,
        binding: ActivityMainBinding,
        state: ConnectVisualState
    ) {}
}
