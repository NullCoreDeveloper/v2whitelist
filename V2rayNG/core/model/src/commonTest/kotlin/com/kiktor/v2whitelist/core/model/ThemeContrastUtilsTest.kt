package com.kiktor.v2whitelist.core.model

import com.kiktor.v2whitelist.core.model.theme.ThemeContrastUtils
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ThemeContrastUtilsTest {

    @Test
    fun testLuminanceAndExtremeContrast() {
        assertEquals(0.0, ThemeContrastUtils.relativeLuminance(0xFF000000.toInt()), 1e-9)
        assertEquals(1.0, ThemeContrastUtils.relativeLuminance(0xFFFFFFFF.toInt()), 1e-9)
        assertEquals(
            21.0,
            ThemeContrastUtils.contrastRatio(0xFFFFFFFF.toInt(), 0xFF000000.toInt()),
            1e-6
        )
        assertEquals(
            1.0,
            ThemeContrastUtils.contrastRatio(0xFF123456.toInt(), 0xFF123456.toInt()),
            1e-6
        )
    }

    @Test
    fun testContrastSymmetryForOpaqueColors() {
        val a = 0xFF5BB8F5.toInt()
        val b = 0xFF071324.toInt()
        assertEquals(
            ThemeContrastUtils.contrastRatio(a, b),
            ThemeContrastUtils.contrastRatio(b, a),
            1e-9
        )
    }

    @Test
    fun testCompositeOverAlphaBlending() {
        val fgOpaque = 0xFF112233.toInt()
        val fgTransparent = 0x00112233
        val bg = 0xFF445566.toInt()
        assertEquals(fgOpaque, ThemeContrastUtils.compositeOver(fgOpaque, bg))
        assertEquals(bg, ThemeContrastUtils.compositeOver(fgTransparent, bg))

        val halfWhiteOverBlack = ThemeContrastUtils.compositeOver(0x80FFFFFF.toInt(), 0xFF000000.toInt())
        val r = (halfWhiteOverBlack ushr 16) and 0xFF
        val g = (halfWhiteOverBlack ushr 8) and 0xFF
        val b = halfWhiteOverBlack and 0xFF
        assertTrue(abs(r - 128) <= 1 && abs(g - 128) <= 1 && abs(b - 128) <= 1)
    }

    @Test
    fun testContrastOnTranslucentSurface() {
        val ratio = ThemeContrastUtils.contrastOnSurface(
            foregroundArgb = 0xFFF1F5F9.toInt(),
            surfaceArgb = 0xBF10263D.toInt(),
            baseBackgroundArgb = 0xFF071324.toInt()
        )
        assertTrue(ratio >= ThemeContrastUtils.WCAG_AA_NORMAL_TEXT, "Expected >= 4.5, got $ratio")
    }

    @Test
    fun testAccentTextOnFallback() {
        val white = 0xFFFFFFFF.toInt()
        val black = 0xFF000000.toInt()
        val brightCyan = 0xFF00E5FF.toInt()
        val darkBlue = 0xFF0055AA.toInt()

        assertEquals(black, ThemeContrastUtils.accentTextOn(white, white, brightCyan, black))
        assertEquals(darkBlue, ThemeContrastUtils.accentTextOn(white, white, darkBlue, black))
    }

    @Test
    fun testCheckPairFormatting() {
        assertNull(
            ThemeContrastUtils.checkPair(
                themeName = "CLASSIC",
                pairName = "white/black",
                foregroundArgb = 0xFFFFFFFF.toInt(),
                backgroundArgb = 0xFF000000.toInt()
            )
        )
        val err = ThemeContrastUtils.checkPair(
            themeName = "NEW_YEAR",
            pairName = "onSurfaceVariant/card",
            foregroundArgb = 0xFF666666.toInt(),
            backgroundArgb = 0xFF333333.toInt()
        )
        assertNotNull(err)
        assertTrue(err.contains("NEW_YEAR"))
        assertTrue(err.contains("onSurfaceVariant/card"))
        assertTrue(err.contains("< 4.5"))
    }
}
