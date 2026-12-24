package com.kiktor.v2whitelist.core.model.theme

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Shared WCAG 2.1 contrast calculation helpers for Android and Desktop theme checks
 * and runtime contrast fallbacks. Operates on 32-bit ARGB integers with zero UI dependencies.
 */
object ThemeContrastUtils {
    const val WCAG_AA_NORMAL_TEXT: Double = 4.5
    const val WCAG_AA_LARGE_OR_UI: Double = 3.0

    fun relativeLuminance(argb: Int): Double {
        val r = linearize(((argb ushr 16) and 0xFF) / 255.0)
        val g = linearize(((argb ushr 8) and 0xFF) / 255.0)
        val b = linearize((argb and 0xFF) / 255.0)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    /**
     * Composites [foregroundArgb] over [backgroundArgb] using standard Porter-Duff SrcOver.
     */
    fun compositeOver(foregroundArgb: Int, backgroundArgb: Int): Int {
        val fgAlpha = (foregroundArgb ushr 24) and 0xFF
        if (fgAlpha == 255) return foregroundArgb
        if (fgAlpha == 0) return backgroundArgb

        val bgAlpha = (backgroundArgb ushr 24) and 0xFF
        val sa = fgAlpha / 255.0
        val da = bgAlpha / 255.0
        val outA = sa + da * (1.0 - sa)
        if (outA <= 0.0) return 0

        val outR = compositeChannel((foregroundArgb ushr 16) and 0xFF, sa, (backgroundArgb ushr 16) and 0xFF, da, outA)
        val outG = compositeChannel((foregroundArgb ushr 8) and 0xFF, sa, (backgroundArgb ushr 8) and 0xFF, da, outA)
        val outB = compositeChannel(foregroundArgb and 0xFF, sa, backgroundArgb and 0xFF, da, outA)
        val outAByte = (outA * 255.0).roundToInt().coerceIn(0, 255)

        return (outAByte shl 24) or (outR shl 16) or (outG shl 8) or outB
    }

    /**
     * Computes the WCAG 2.1 contrast ratio between [foregroundArgb] and [backgroundArgb].
     * If [foregroundArgb] is translucent, it is composited over [backgroundArgb] first.
     */
    fun contrastRatio(foregroundArgb: Int, backgroundArgb: Int): Double {
        val fgAlpha = (foregroundArgb ushr 24) and 0xFF
        val effectiveFg = if (fgAlpha < 255) compositeOver(foregroundArgb, backgroundArgb) else foregroundArgb
        val l1 = relativeLuminance(effectiveFg)
        val l2 = relativeLuminance(backgroundArgb)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    /**
     * Computes contrast of [foregroundArgb] over a potentially translucent [surfaceArgb]
     * drawn on top of [baseBackgroundArgb].
     */
    fun contrastOnSurface(foregroundArgb: Int, surfaceArgb: Int, baseBackgroundArgb: Int): Double {
        val effectiveBg = compositeOver(surfaceArgb, baseBackgroundArgb)
        return contrastRatio(foregroundArgb, effectiveBg)
    }

    /**
     * Runtime safety helper: returns [accentArgb] if it achieves at least [minRatio] contrast
     * against [surfaceArgb] composited over [backgroundArgb], otherwise returns [fallbackArgb].
     */
    fun accentTextOn(
        surfaceArgb: Int,
        backgroundArgb: Int,
        accentArgb: Int,
        fallbackArgb: Int,
        minRatio: Double = WCAG_AA_NORMAL_TEXT
    ): Int {
        val effectiveBg = compositeOver(surfaceArgb, backgroundArgb)
        return if (contrastRatio(accentArgb, effectiveBg) >= minRatio) accentArgb else fallbackArgb
    }

    fun formatHex(argb: Int): String =
        "#${argb.toUInt().toString(16).uppercase().padStart(8, '0')}"

    fun formatRatio(ratio: Double): String {
        val scaled = (ratio * 100.0).roundToInt()
        val whole = scaled / 100
        val frac = (scaled % 100).toString().padStart(2, '0')
        return "$whole.$frac"
    }

    /**
     * Returns `null` if the contrast meets [minRatio], or a readable failure description otherwise.
     */
    fun checkPair(
        themeName: String,
        pairName: String,
        foregroundArgb: Int,
        backgroundArgb: Int,
        minRatio: Double = WCAG_AA_NORMAL_TEXT
    ): String? {
        val ratio = contrastRatio(foregroundArgb, backgroundArgb)
        return if (ratio >= minRatio) {
            null
        } else {
            "$themeName $pairName contrast=${formatRatio(ratio)} < $minRatio " +
                "(fg=${formatHex(foregroundArgb)}, bg=${formatHex(backgroundArgb)})"
        }
    }

    private fun linearize(channel: Double): Double =
        if (channel <= 0.03928) channel / 12.92 else ((channel + 0.055) / 1.055).pow(2.4)

    private fun compositeChannel(fg: Int, sa: Double, bg: Int, da: Double, outA: Double): Int =
        ((fg * sa + bg * da * (1.0 - sa)) / outA).roundToInt().coerceIn(0, 255)
}
