package com.kiktor.v2whitelist.desktop.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.kiktor.v2whitelist.core.model.theme.ThemeContrastUtils
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail

class DesktopThemeContrastTest {

    private val palettes = listOf("CYAN", "BLUE", "MINT", "PURPLE", "AMBER", "ROSE")

    @Test
    fun testAllRegisteredThemesAndPalettesMeetWcagAA() {
        val failures = mutableListOf<String>()

        // 1. All custom visual themes registered in DesktopThemeRegistry
        for (theme in DesktopThemeRegistry.availableThemes()) {
            val spec = DesktopThemeRegistry.get(theme)
            val scheme = spec.colorScheme ?: continue
            checkColorScheme(theme.name, scheme, failures, cardAlpha = spec.statusCardAlpha.coerceAtMost(0.82f))
        }

        // 2. Classic theme palettes across LIGHT, DARK and AMOLED modes
        for (palette in palettes) {
            checkColorScheme("CLASSIC_LIGHT_$palette", buildLightScheme(palette), failures)
            checkColorScheme("CLASSIC_DARK_$palette", buildDarkScheme(palette, isAmoled = false), failures)
            checkColorScheme("CLASSIC_AMOLED_$palette", buildDarkScheme(palette, isAmoled = true), failures)
        }

        if (failures.isNotEmpty()) {
            fail("WCAG AA contrast violations:\n" + failures.joinToString("\n"))
        }
    }

    @Test
    fun testAccentTextOnComposeWrapper() {
        val chosen = accentTextOn(
            surface = Color(0xFFFFFFFF),
            background = Color(0xFFF6F8FA),
            accent = Color(0xFF00E5FF),
            fallbackLabel = Color(0xFF1F2328)
        )
        assertEquals(Color(0xFF1F2328), chosen)
    }

    private fun checkColorScheme(
        themeName: String,
        scheme: ColorScheme,
        failures: MutableList<String>,
        cardAlpha: Float = 0.82f
    ) {
        val bg = scheme.background.toArgb()
        val surface = scheme.surface.toArgb()
        val surfaceVariant = scheme.surfaceVariant.toArgb()
        val translucentCard = ThemeContrastUtils.compositeOver(
            foregroundArgb = scheme.surfaceVariant.copy(alpha = cardAlpha).toArgb(),
            backgroundArgb = bg
        )

        val pairs = listOf(
            "onBackground/background" to (scheme.onBackground.toArgb() to bg),
            "onSurface/surface" to (scheme.onSurface.toArgb() to surface),
            "onSurface/surfaceVariant" to (scheme.onSurface.toArgb() to surfaceVariant),
            "onSurface/translucentCard" to (scheme.onSurface.toArgb() to translucentCard),
            "onSurfaceVariant/background" to (scheme.onSurfaceVariant.toArgb() to bg),
            "onSurfaceVariant/surface" to (scheme.onSurfaceVariant.toArgb() to surface),
            "onSurfaceVariant/surfaceVariant" to (scheme.onSurfaceVariant.toArgb() to surfaceVariant),
            "onSurfaceVariant/translucentCard" to (scheme.onSurfaceVariant.toArgb() to translucentCard),
            "primary/background" to (scheme.primary.toArgb() to bg),
            "primary/surface" to (scheme.primary.toArgb() to surface),
            "primary/surfaceVariant" to (scheme.primary.toArgb() to surfaceVariant),
            "primary/translucentCard" to (scheme.primary.toArgb() to translucentCard),
            "onPrimary/primary" to (scheme.onPrimary.toArgb() to scheme.primary.toArgb()),
            "onSecondary/secondary" to (scheme.onSecondary.toArgb() to scheme.secondary.toArgb()),
            "onError/error" to (scheme.onError.toArgb() to scheme.error.toArgb())
        )

        for ((pairName, colors) in pairs) {
            val failure = ThemeContrastUtils.checkPair(
                themeName = themeName,
                pairName = pairName,
                foregroundArgb = colors.first,
                backgroundArgb = colors.second,
                minRatio = ThemeContrastUtils.WCAG_AA_NORMAL_TEXT
            )
            if (failure != null) {
                failures.add(failure)
            }
        }
    }
}
