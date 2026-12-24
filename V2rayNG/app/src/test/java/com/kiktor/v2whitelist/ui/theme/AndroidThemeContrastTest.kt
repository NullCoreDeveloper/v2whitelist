package com.kiktor.v2whitelist.ui.theme

import com.kiktor.v2whitelist.core.model.theme.AppVisualTheme
import com.kiktor.v2whitelist.core.model.theme.ThemeContrastUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class AndroidThemeContrastTest {

    @Test
    fun testAllRegisteredThemesCoveredInContrastAudit() {
        val audited = setOf(
            AppVisualTheme.CLASSIC,
            AppVisualTheme.NEW_YEAR,
            AppVisualTheme.MEDIEVAL,
            AppVisualTheme.NOTHING,
            AppVisualTheme.SOULS,
            AppVisualTheme.CYBERPUNK,
            AppVisualTheme.STALKER,
            AppVisualTheme.BUBBLE,
            AppVisualTheme.CASINO,
            AppVisualTheme.SPACE
        )
        val registered = ThemeRegistry.availableThemes().toSet()
        assertEquals(
            "Update AndroidThemeContrastTest when registering a new theme in ThemeRegistry",
            audited,
            registered
        )
    }

    @Test
    fun testAndroidColorPalettesMeetWcagAA() {
        val baseColors = parseColorsXml(resolveResFile("src/main/res/values/colors.xml"))
        val nightColors = baseColors + parseColorsXml(resolveResFile("src/main/res/values-night/colors.xml"))
        val failures = mutableListOf<String>()

        checkMaterialPalette("CLASSIC_LIGHT", baseColors, failures)
        checkMaterialPalette("CLASSIC_DARK", nightColors, failures)
        checkAmoledPalette("CLASSIC_AMOLED", nightColors, failures)
        checkNewYearPalette("NEW_YEAR", baseColors, failures)
        checkMedievalPalette("MEDIEVAL", baseColors, failures)
        checkNothingPalette("NOTHING", baseColors, failures)
        checkSoulsPalette("SOULS", baseColors, failures)
        checkCyberpunkPalette("CYBERPUNK", baseColors, failures)
        checkStalkerPalette("STALKER", baseColors, failures)
        checkBubblePalette("BUBBLE", baseColors, failures)
        checkCasinoPalette("CASINO", baseColors, failures)
        checkSpacePalette("SPACE", baseColors, failures)

        if (failures.isNotEmpty()) {
            fail("WCAG AA contrast violations:\n" + failures.joinToString("\n"))
        }
    }

    private fun checkMaterialPalette(
        themeName: String,
        colors: Map<String, String>,
        failures: MutableList<String>
    ) {
        val bg = resolveArgb("md_theme_background", colors)
        val surface = resolveArgb("md_theme_surface", colors)
        val surfaceVariant = resolveArgb("md_theme_surfaceVariant", colors)
        val onBg = resolveArgb("md_theme_onBackground", colors)
        val onSurface = resolveArgb("md_theme_onSurface", colors)
        val onSurfaceVariant = resolveArgb("md_theme_onSurfaceVariant", colors)
        val primary = resolveArgb("md_theme_primary", colors)

        val pairs = listOf(
            "onBackground/background" to (onBg to bg),
            "onSurface/background" to (onSurface to bg),
            "onSurface/surface" to (onSurface to surface),
            "onSurface/surfaceVariant" to (onSurface to surfaceVariant),
            "onSurfaceVariant/background" to (onSurfaceVariant to bg),
            "onSurfaceVariant/surface" to (onSurfaceVariant to surface),
            "onSurfaceVariant/surfaceVariant" to (onSurfaceVariant to surfaceVariant),
            "primary/background" to (primary to bg),
            "primary/surface" to (primary to surface),
            "primary/surfaceVariant" to (primary to surfaceVariant),
            "onPrimary/primary" to (resolveArgb("md_theme_onPrimary", colors) to primary),
            "onPrimaryContainer/primaryContainer" to (
                resolveArgb("md_theme_onPrimaryContainer", colors) to resolveArgb("md_theme_primaryContainer", colors)
            ),
            "onSecondaryContainer/secondaryContainer" to (
                resolveArgb("md_theme_onSecondaryContainer", colors) to resolveArgb("md_theme_secondaryContainer", colors)
            ),
            "onTertiaryContainer/tertiaryContainer" to (
                resolveArgb("md_theme_onTertiaryContainer", colors) to resolveArgb("md_theme_tertiaryContainer", colors)
            ),
            "onError/error" to (resolveArgb("md_theme_onError", colors) to resolveArgb("md_theme_error", colors)),
            "onErrorContainer/errorContainer" to (
                resolveArgb("md_theme_onErrorContainer", colors) to resolveArgb("md_theme_errorContainer", colors)
            )
        )

        checkPairs(themeName, pairs, failures)
    }

    private fun checkAmoledPalette(
        themeName: String,
        colors: Map<String, String>,
        failures: MutableList<String>
    ) {
        val amoledSurfaces = listOf(
            "color_amoled_black",
            "color_amoled_surface_container",
            "color_amoled_surface_container_high",
            "color_amoled_surface_container_highest",
            "color_amoled_surface_variant"
        )
        val onBg = resolveArgb("md_theme_onBackground", colors)
        val onSurface = resolveArgb("md_theme_onSurface", colors)
        val onSurfaceVariant = resolveArgb("md_theme_onSurfaceVariant", colors)
        val primary = resolveArgb("md_theme_primary", colors)

        val pairs = mutableListOf(
            "onBackground/color_amoled_black" to (onBg to resolveArgb("color_amoled_black", colors))
        )
        for (surfName in amoledSurfaces) {
            val surf = resolveArgb(surfName, colors)
            pairs.add("onSurface/$surfName" to (onSurface to surf))
            pairs.add("onSurfaceVariant/$surfName" to (onSurfaceVariant to surf))
            pairs.add("primary/$surfName" to (primary to surf))
        }

        checkPairs(themeName, pairs, failures)
    }

    private fun checkNewYearPalette(
        themeName: String,
        colors: Map<String, String>,
        failures: MutableList<String>
    ) {
        val bgDeep = resolveArgb("ny_bg_deep", colors)
        val surfaces = mapOf(
            "ny_bg_deep" to bgDeep,
            "ny_surface" to resolveArgb("ny_surface", colors),
            "ny_surface_variant" to resolveArgb("ny_surface_variant", colors),
            "ny_surface_container" to resolveArgb("ny_surface_container", colors),
            "ny_surface_container_high" to resolveArgb("ny_surface_container_high", colors),
            "ny_surface_container_highest" to resolveArgb("ny_surface_container_highest", colors),
            "statusCard_translucent" to ThemeContrastUtils.compositeOver(0xBF10263D.toInt(), bgDeep)
        )
        val onSurface = resolveArgb("ny_on_surface", colors)
        val onSurfaceVariant = resolveArgb("ny_on_surface_variant", colors)
        val primary = resolveArgb("ny_primary", colors)

        val pairs = mutableListOf<Pair<String, Pair<Int, Int>>>()
        for ((surfName, surfArgb) in surfaces) {
            pairs.add("ny_on_surface/$surfName" to (onSurface to surfArgb))
            pairs.add("ny_on_surface_variant/$surfName" to (onSurfaceVariant to surfArgb))
            pairs.add("ny_primary/$surfName" to (primary to surfArgb))
        }

        pairs.add("ny_on_primary/ny_primary" to (resolveArgb("ny_on_primary", colors) to primary))
        pairs.add(
            "ny_on_primary_container/ny_primary_container" to (
                resolveArgb("ny_on_primary_container", colors) to resolveArgb("ny_primary_container", colors)
            )
        )
        pairs.add(
            "ny_on_secondary/ny_secondary" to (
                resolveArgb("ny_on_secondary", colors) to resolveArgb("ny_secondary", colors)
            )
        )
        pairs.add(
            "ny_on_secondary_container/ny_secondary_container" to (
                resolveArgb("ny_on_secondary_container", colors) to resolveArgb("ny_secondary_container", colors)
            )
        )
        pairs.add(
            "btnSwitchServer_text/btnSwitchServer_bg" to (
                0xFFE8F5E9.toInt() to ThemeContrastUtils.compositeOver(0x5C2E7D32, bgDeep)
            )
        )

        checkPairs(themeName, pairs, failures)
    }

    private fun checkMedievalPalette(
        themeName: String,
        colors: Map<String, String>,
        failures: MutableList<String>
    ) {
        val bgDeep = resolveArgb("med_bg_deep", colors)
        val surfaces = mapOf(
            "med_bg_deep" to bgDeep,
            "med_surface" to resolveArgb("med_surface", colors),
            "med_surface_variant" to resolveArgb("med_surface_variant", colors),
            "med_surface_container" to resolveArgb("med_surface_container", colors),
            "med_surface_container_high" to resolveArgb("med_surface_container_high", colors),
            "med_surface_container_highest" to resolveArgb("med_surface_container_highest", colors),
            "statusCard_translucent" to ThemeContrastUtils.compositeOver(0xD9241E1A.toInt(), bgDeep)
        )
        val onSurface = resolveArgb("med_on_surface", colors)
        val onSurfaceVariant = resolveArgb("med_on_surface_variant", colors)
        val primary = resolveArgb("med_primary", colors)

        val pairs = mutableListOf<Pair<String, Pair<Int, Int>>>()
        for ((surfName, surfArgb) in surfaces) {
            pairs.add("med_on_surface/$surfName" to (onSurface to surfArgb))
            pairs.add("med_on_surface_variant/$surfName" to (onSurfaceVariant to surfArgb))
            pairs.add("med_primary/$surfName" to (primary to surfArgb))
        }

        pairs.add("med_on_primary/med_primary" to (resolveArgb("med_on_primary", colors) to primary))
        pairs.add(
            "med_on_primary_container/med_primary_container" to (
                resolveArgb("med_on_primary_container", colors) to resolveArgb("med_primary_container", colors)
            )
        )
        pairs.add(
            "med_on_secondary/med_secondary" to (
                resolveArgb("med_on_secondary", colors) to resolveArgb("med_secondary", colors)
            )
        )
        pairs.add(
            "med_on_secondary_container/med_secondary_container" to (
                resolveArgb("med_on_secondary_container", colors) to resolveArgb("med_secondary_container", colors)
            )
        )
        pairs.add(
            "btnSwitchServer_text/btnSwitchServer_bg" to (
                0xFFECFDF5.toInt() to ThemeContrastUtils.compositeOver(0x66166534, bgDeep)
            )
        )

        checkPairs(themeName, pairs, failures)
    }

    private fun checkNothingPalette(
        themeName: String,
        colors: Map<String, String>,
        failures: MutableList<String>
    ) {
        val bgDeep = resolveArgb("nth_bg_deep", colors)
        val surfaces = mapOf(
            "nth_bg_deep" to bgDeep,
            "nth_surface" to resolveArgb("nth_surface", colors),
            "nth_surface_variant" to resolveArgb("nth_surface_variant", colors),
            "nth_surface_container" to resolveArgb("nth_surface_container", colors),
            "nth_surface_container_high" to resolveArgb("nth_surface_container_high", colors),
            "nth_surface_container_highest" to resolveArgb("nth_surface_container_highest", colors),
            "statusCard_translucent" to ThemeContrastUtils.compositeOver(0xE60E0E0E.toInt(), bgDeep)
        )
        val onSurface = resolveArgb("nth_on_surface", colors)
        val onSurfaceVariant = resolveArgb("nth_on_surface_variant", colors)
        val primary = resolveArgb("nth_primary", colors)

        val pairs = mutableListOf<Pair<String, Pair<Int, Int>>>()
        for ((surfName, surfArgb) in surfaces) {
            pairs.add("nth_on_surface/$surfName" to (onSurface to surfArgb))
            pairs.add("nth_on_surface_variant/$surfName" to (onSurfaceVariant to surfArgb))
            pairs.add("nth_primary/$surfName" to (primary to surfArgb))
        }

        pairs.add("nth_on_primary/nth_primary" to (resolveArgb("nth_on_primary", colors) to primary))
        pairs.add(
            "nth_on_primary_container/nth_primary_container" to (
                resolveArgb("nth_on_primary_container", colors) to resolveArgb("nth_primary_container", colors)
            )
        )
        pairs.add(
            "nth_on_secondary/nth_secondary" to (
                resolveArgb("nth_on_secondary", colors) to resolveArgb("nth_secondary", colors)
            )
        )
        pairs.add(
            "nth_on_secondary_container/nth_secondary_container" to (
                resolveArgb("nth_on_secondary_container", colors) to resolveArgb("nth_secondary_container", colors)
            )
        )
        pairs.add("btnSwitchServer_text/btnSwitchServer_bg" to (0xFFF4F4F5.toInt() to 0xFF1A1A1D.toInt()))

        checkPairs(themeName, pairs, failures)
    }

    private fun checkSoulsPalette(
        themeName: String,
        colors: Map<String, String>,
        failures: MutableList<String>
    ) {
        val bgDeep = resolveArgb("souls_bg_deep", colors)
        val surfaces = mapOf(
            "souls_bg_deep" to bgDeep,
            "souls_surface" to resolveArgb("souls_surface", colors),
            "souls_surface_variant" to resolveArgb("souls_surface_variant", colors),
            "souls_surface_container" to resolveArgb("souls_surface_container", colors),
            "souls_surface_container_high" to resolveArgb("souls_surface_container_high", colors),
            "souls_surface_container_highest" to resolveArgb("souls_surface_container_highest", colors),
            "statusCard_translucent" to ThemeContrastUtils.compositeOver(0xE01C1815.toInt(), bgDeep)
        )
        val onSurface = resolveArgb("souls_on_surface", colors)
        val onSurfaceVariant = resolveArgb("souls_on_surface_variant", colors)
        val primary = resolveArgb("souls_primary", colors)

        val pairs = mutableListOf<Pair<String, Pair<Int, Int>>>()
        for ((surfName, surfArgb) in surfaces) {
            pairs.add("souls_on_surface/$surfName" to (onSurface to surfArgb))
            pairs.add("souls_on_surface_variant/$surfName" to (onSurfaceVariant to surfArgb))
            pairs.add("souls_primary/$surfName" to (primary to surfArgb))
        }

        pairs.add("souls_on_primary/souls_primary" to (resolveArgb("souls_on_primary", colors) to primary))
        pairs.add(
            "souls_on_primary_container/souls_primary_container" to (
                resolveArgb("souls_on_primary_container", colors) to resolveArgb("souls_primary_container", colors)
            )
        )
        pairs.add(
            "souls_on_secondary/souls_secondary" to (
                resolveArgb("souls_on_secondary", colors) to resolveArgb("souls_secondary", colors)
            )
        )
        pairs.add(
            "souls_on_secondary_container/souls_secondary_container" to (
                resolveArgb("souls_on_secondary_container", colors) to resolveArgb("souls_secondary_container", colors)
            )
        )
        pairs.add(
            "souls_on_error/souls_error" to (
                resolveArgb("souls_on_error", colors) to resolveArgb("souls_error", colors)
            )
        )
        pairs.add("btnSwitchServer_text/btnSwitchServer_bg" to (0xFFF0E6D2.toInt() to 0xFF332B24.toInt()))

        checkPairs(themeName, pairs, failures)
    }

    private fun checkCyberpunkPalette(
        themeName: String,
        colors: Map<String, String>,
        failures: MutableList<String>
    ) {
        val bgDeep = resolveArgb("cp_bg_deep", colors)
        val surfaces = mapOf(
            "cp_bg_deep" to bgDeep,
            "cp_surface" to resolveArgb("cp_surface", colors),
            "cp_surface_variant" to resolveArgb("cp_surface_variant", colors),
            "cp_surface_container" to resolveArgb("cp_surface_container", colors),
            "cp_surface_container_high" to resolveArgb("cp_surface_container_high", colors),
            "cp_surface_container_highest" to resolveArgb("cp_surface_container_highest", colors),
            "statusCard_translucent" to ThemeContrastUtils.compositeOver(0xE612121F.toInt(), bgDeep)
        )
        val onSurface = resolveArgb("cp_on_surface", colors)
        val onSurfaceVariant = resolveArgb("cp_on_surface_variant", colors)
        val primary = resolveArgb("cp_primary", colors)

        val pairs = mutableListOf<Pair<String, Pair<Int, Int>>>()
        for ((surfName, surfArgb) in surfaces) {
            pairs.add("cp_on_surface/$surfName" to (onSurface to surfArgb))
            pairs.add("cp_on_surface_variant/$surfName" to (onSurfaceVariant to surfArgb))
            pairs.add("cp_primary/$surfName" to (primary to surfArgb))
        }

        pairs.add("cp_on_primary/cp_primary" to (resolveArgb("cp_on_primary", colors) to primary))
        pairs.add(
            "cp_on_primary_container/cp_primary_container" to (
                resolveArgb("cp_on_primary_container", colors) to resolveArgb("cp_primary_container", colors)
            )
        )
        pairs.add(
            "cp_on_secondary/cp_secondary" to (
                resolveArgb("cp_on_secondary", colors) to resolveArgb("cp_secondary", colors)
            )
        )
        pairs.add(
            "cp_on_secondary_container/cp_secondary_container" to (
                resolveArgb("cp_on_secondary_container", colors) to resolveArgb("cp_secondary_container", colors)
            )
        )
        pairs.add(
            "cp_on_error/cp_error" to (
                resolveArgb("cp_on_error", colors) to resolveArgb("cp_error", colors)
            )
        )
        pairs.add("btnSwitchServer_text/btnSwitchServer_bg" to (0xFFB8F2FA.toInt() to 0xFF0E3A44.toInt()))

        checkPairs(themeName, pairs, failures)
    }

    private fun checkStalkerPalette(
        themeName: String,
        colors: Map<String, String>,
        failures: MutableList<String>
    ) {
        val bgDeep = resolveArgb("stalker_bg_deep", colors)
        val surfaces = mapOf(
            "stalker_bg_deep" to bgDeep,
            "stalker_surface" to resolveArgb("stalker_surface", colors),
            "stalker_surface_variant" to resolveArgb("stalker_surface_variant", colors),
            "stalker_surface_container" to resolveArgb("stalker_surface_container", colors),
            "stalker_surface_container_high" to resolveArgb("stalker_surface_container_high", colors),
            "stalker_surface_container_highest" to resolveArgb("stalker_surface_container_highest", colors),
            "statusCard_translucent" to ThemeContrastUtils.compositeOver(0xE01E251C.toInt(), bgDeep)
        )
        val onSurface = resolveArgb("stalker_on_surface", colors)
        val onSurfaceVariant = resolveArgb("stalker_on_surface_variant", colors)
        val primary = resolveArgb("stalker_primary", colors)

        val pairs = mutableListOf<Pair<String, Pair<Int, Int>>>()
        for ((surfName, surfArgb) in surfaces) {
            pairs.add("stalker_on_surface/$surfName" to (onSurface to surfArgb))
            pairs.add("stalker_on_surface_variant/$surfName" to (onSurfaceVariant to surfArgb))
            pairs.add("stalker_primary/$surfName" to (primary to surfArgb))
        }

        pairs.add("stalker_on_primary/stalker_primary" to (resolveArgb("stalker_on_primary", colors) to primary))
        pairs.add(
            "stalker_on_primary_container/stalker_primary_container" to (
                resolveArgb("stalker_on_primary_container", colors) to resolveArgb("stalker_primary_container", colors)
            )
        )
        pairs.add(
            "stalker_on_secondary/stalker_secondary" to (
                resolveArgb("stalker_on_secondary", colors) to resolveArgb("stalker_secondary", colors)
            )
        )
        pairs.add(
            "stalker_on_secondary_container/stalker_secondary_container" to (
                resolveArgb("stalker_on_secondary_container", colors) to resolveArgb("stalker_secondary_container", colors)
            )
        )
        pairs.add(
            "stalker_on_error/stalker_error" to (
                resolveArgb("stalker_on_error", colors) to resolveArgb("stalker_error", colors)
            )
        )
        pairs.add("btnSwitchServer_text/btnSwitchServer_bg" to (0xFFE2F3B2.toInt() to 0xFF2F3E20.toInt()))

        checkPairs(themeName, pairs, failures)
    }

    private fun checkBubblePalette(
        themeName: String,
        colors: Map<String, String>,
        failures: MutableList<String>
    ) {
        val bgDeep = resolveArgb("bub_bg_deep", colors)
        val surfaces = mapOf(
            "bub_bg_deep" to bgDeep,
            "bub_surface" to resolveArgb("bub_surface", colors),
            "bub_surface_variant" to resolveArgb("bub_surface_variant", colors),
            "bub_surface_container" to resolveArgb("bub_surface_container", colors),
            "bub_surface_container_high" to resolveArgb("bub_surface_container_high", colors),
            "bub_surface_container_highest" to resolveArgb("bub_surface_container_highest", colors),
            "statusCard_translucent" to ThemeContrastUtils.compositeOver(0x8A173654.toInt(), bgDeep)
        )
        val onSurface = resolveArgb("bub_on_surface", colors)
        val onSurfaceVariant = resolveArgb("bub_on_surface_variant", colors)
        val primary = resolveArgb("bub_primary", colors)

        val pairs = mutableListOf<Pair<String, Pair<Int, Int>>>()
        for ((surfName, surfArgb) in surfaces) {
            pairs.add("bub_on_surface/$surfName" to (onSurface to surfArgb))
            pairs.add("bub_on_surface_variant/$surfName" to (onSurfaceVariant to surfArgb))
            pairs.add("bub_primary/$surfName" to (primary to surfArgb))
        }

        pairs.add("bub_on_primary/bub_primary" to (resolveArgb("bub_on_primary", colors) to primary))
        pairs.add(
            "bub_on_primary_container/bub_primary_container" to (
                resolveArgb("bub_on_primary_container", colors) to resolveArgb("bub_primary_container", colors)
            )
        )
        pairs.add(
            "bub_on_secondary/bub_secondary" to (
                resolveArgb("bub_on_secondary", colors) to resolveArgb("bub_secondary", colors)
            )
        )
        pairs.add(
            "bub_on_secondary_container/bub_secondary_container" to (
                resolveArgb("bub_on_secondary_container", colors) to resolveArgb("bub_secondary_container", colors)
            )
        )
        pairs.add(
            "bub_on_error/bub_error" to (
                resolveArgb("bub_on_error", colors) to resolveArgb("bub_error", colors)
            )
        )
        pairs.add(
            "btnSwitchServer_text/btnSwitchServer_bg" to (
                0xFFE0FBFC.toInt() to ThemeContrastUtils.compositeOver(0x801C4C66.toInt(), bgDeep)
            )
        )

        checkPairs(themeName, pairs, failures)
    }

    private fun checkCasinoPalette(
        themeName: String,
        colors: Map<String, String>,
        failures: MutableList<String>
    ) {
        val bgDeep = resolveArgb("cas_bg_deep", colors)
        val surfaces = mapOf(
            "cas_bg_deep" to bgDeep,
            "cas_surface" to resolveArgb("cas_surface", colors),
            "cas_surface_variant" to resolveArgb("cas_surface_variant", colors),
            "cas_surface_container" to resolveArgb("cas_surface_container", colors),
            "cas_surface_container_high" to resolveArgb("cas_surface_container_high", colors),
            "cas_surface_container_highest" to resolveArgb("cas_surface_container_highest", colors),
            "statusCard_translucent" to ThemeContrastUtils.compositeOver(0xE80A241B.toInt(), bgDeep)
        )
        val onSurface = resolveArgb("cas_on_surface", colors)
        val onSurfaceVariant = resolveArgb("cas_on_surface_variant", colors)
        val primary = resolveArgb("cas_primary", colors)

        val pairs = mutableListOf<Pair<String, Pair<Int, Int>>>()
        for ((surfName, surfArgb) in surfaces) {
            pairs.add("cas_on_surface/$surfName" to (onSurface to surfArgb))
            pairs.add("cas_on_surface_variant/$surfName" to (onSurfaceVariant to surfArgb))
            pairs.add("cas_primary/$surfName" to (primary to surfArgb))
        }

        pairs.add("cas_on_primary/cas_primary" to (resolveArgb("cas_on_primary", colors) to primary))
        pairs.add(
            "cas_on_primary_container/cas_primary_container" to (
                resolveArgb("cas_on_primary_container", colors) to resolveArgb("cas_primary_container", colors)
            )
        )
        pairs.add(
            "cas_on_secondary/cas_secondary" to (
                resolveArgb("cas_on_secondary", colors) to resolveArgb("cas_secondary", colors)
            )
        )
        pairs.add(
            "cas_on_secondary_container/cas_secondary_container" to (
                resolveArgb("cas_on_secondary_container", colors) to resolveArgb("cas_secondary_container", colors)
            )
        )
        pairs.add(
            "cas_on_error/cas_error" to (
                resolveArgb("cas_on_error", colors) to resolveArgb("cas_error", colors)
            )
        )
        pairs.add("btnSwitchServer_text/btnSwitchServer_bg" to (0xFFFDEEA8.toInt() to 0xFF4A3A0E.toInt()))

        checkPairs(themeName, pairs, failures)
    }

    private fun checkSpacePalette(
        themeName: String,
        colors: Map<String, String>,
        failures: MutableList<String>
    ) {
        val bgDeep = resolveArgb("space_bg_deep", colors)
        val surfaces = mapOf(
            "space_bg_deep" to bgDeep,
            "space_surface" to resolveArgb("space_surface", colors),
            "space_surface_variant" to resolveArgb("space_surface_variant", colors),
            "space_surface_container" to resolveArgb("space_surface_container", colors),
            "space_surface_container_high" to resolveArgb("space_surface_container_high", colors),
            "space_surface_container_highest" to resolveArgb("space_surface_container_highest", colors),
            "statusCard_translucent" to ThemeContrastUtils.compositeOver(0xA30F172A.toInt(), bgDeep)
        )
        val onSurface = resolveArgb("space_on_surface", colors)
        val onSurfaceVariant = resolveArgb("space_on_surface_variant", colors)
        val primary = resolveArgb("space_primary", colors)

        val pairs = mutableListOf<Pair<String, Pair<Int, Int>>>()
        for ((surfName, surfArgb) in surfaces) {
            pairs.add("space_on_surface/$surfName" to (onSurface to surfArgb))
            pairs.add("space_on_surface_variant/$surfName" to (onSurfaceVariant to surfArgb))
            pairs.add("space_primary/$surfName" to (primary to surfArgb))
        }

        pairs.add("space_on_primary/space_primary" to (resolveArgb("space_on_primary", colors) to primary))
        pairs.add(
            "space_on_primary_container/space_primary_container" to (
                resolveArgb("space_on_primary_container", colors) to resolveArgb("space_primary_container", colors)
            )
        )
        pairs.add(
            "space_on_secondary/space_secondary" to (
                resolveArgb("space_on_secondary", colors) to resolveArgb("space_secondary", colors)
            )
        )
        pairs.add(
            "space_on_secondary_container/space_secondary_container" to (
                resolveArgb("space_on_secondary_container", colors) to resolveArgb("space_secondary_container", colors)
            )
        )
        pairs.add(
            "space_on_error/space_error" to (
                resolveArgb("space_on_error", colors) to resolveArgb("space_error", colors)
            )
        )
        pairs.add(
            "btnSwitchServer_text/btnSwitchServer_bg" to (
                0xFFE0F2FE.toInt() to ThemeContrastUtils.compositeOver(0x80133C5E.toInt(), bgDeep)
            )
        )

        checkPairs(themeName, pairs, failures)
    }

    private fun checkPairs(
        themeName: String,
        pairs: List<Pair<String, Pair<Int, Int>>>,
        failures: MutableList<String>
    ) {
        for ((pairName, pairColors) in pairs) {
            val failure = ThemeContrastUtils.checkPair(
                themeName = themeName,
                pairName = pairName,
                foregroundArgb = pairColors.first,
                backgroundArgb = pairColors.second,
                minRatio = ThemeContrastUtils.WCAG_AA_NORMAL_TEXT
            )
            if (failure != null) {
                failures.add(failure)
            }
        }
    }

    private fun resolveResFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        val fromRoot = File("app/$relativePath")
        if (fromRoot.exists()) return fromRoot
        error("Could not find resource file: $relativePath (cwd=${File(".").absolutePath})")
    }

    private fun parseColorsXml(file: File): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("color")
        val map = LinkedHashMap<String, String>()
        for (i in 0 until nodes.length) {
            val element = nodes.item(i) as? Element ?: continue
            val name = element.getAttribute("name").trim()
            val value = element.textContent.trim()
            if (name.isNotEmpty() && value.isNotEmpty()) {
                map[name] = value
            }
        }
        return map
    }

    private fun resolveArgb(name: String, colors: Map<String, String>, depth: Int = 0): Int {
        require(depth < 8) { "Circular @color reference involving $name" }
        val raw = colors[name] ?: error("Color '$name' not found in colors.xml")
        if (raw.startsWith("@color/")) {
            return resolveArgb(raw.removePrefix("@color/"), colors, depth + 1)
        }
        val hex = raw.removePrefix("#")
        return when (hex.length) {
            6 -> (0xFF000000L or hex.toLong(16)).toInt()
            8 -> hex.toLong(16).toInt()
            else -> error("Unsupported color format for '$name': $raw")
        }
    }
}
