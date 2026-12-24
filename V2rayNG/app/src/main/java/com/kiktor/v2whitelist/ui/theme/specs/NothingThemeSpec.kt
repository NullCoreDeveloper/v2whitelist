package com.kiktor.v2whitelist.ui.theme.specs

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import com.kiktor.v2whitelist.R
import com.kiktor.v2whitelist.core.model.theme.AppVisualTheme
import com.kiktor.v2whitelist.core.model.theme.ConnectVisualState
import com.kiktor.v2whitelist.core.model.theme.DotMatrixGlyphs
import com.kiktor.v2whitelist.databinding.ActivityMainBinding
import com.kiktor.v2whitelist.ui.theme.AppThemeSpec
import com.kiktor.v2whitelist.ui.theme.ThemeBackdropRenderer
import com.kiktor.v2whitelist.ui.theme.ThemeHeroRenderer
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

/**
 * Nothing-inspired OLED monochrome theme:
 * deep #050505 background, dot-matrix grid, red scan beam during connecting,
 * 24-segment Glyph LED ring, signature #D71921 dot, and procedural 5x7 dot-matrix dial.
 */
object NothingThemeSpec : AppThemeSpec {
    override val theme: AppVisualTheme = AppVisualTheme.NOTHING
    override val titleRes: Int = R.string.visual_theme_nothing
    override val themeOverlayRes: Int = R.style.ThemeOverlay_App_Nothing
    override val prefersDarkSystemBars: Boolean = true
    override val usesCustomHero: Boolean = true

    override fun createBackdropRenderer(context: Context): ThemeBackdropRenderer =
        NothingBackdropRenderer(context)

    override fun createHeroRenderer(context: Context): ThemeHeroRenderer =
        NothingHeroRenderer(context)

    override fun applyMainScreenStyle(
        context: Context,
        binding: ActivityMainBinding,
        state: ConnectVisualState
    ) {
        val density = context.resources.displayMetrics.density
        val oneDp = (1f * density).toInt().coerceAtLeast(1)

        binding.statusCard.setCardBackgroundColor(0xE60E0E0E.toInt())
        binding.statusCard.strokeWidth = oneDp
        binding.statusCard.strokeColor = when (state) {
            ConnectVisualState.CONNECTING, ConnectVisualState.ERROR -> 0x99D71921.toInt()
            ConnectVisualState.CONNECTED -> 0x80F4F4F5.toInt()
            ConnectVisualState.DISCONNECTED -> 0x44FFFFFF
        }

        binding.btnOpenServerList.backgroundTintList = ColorStateList.valueOf(0xFF1F1F23.toInt())
        binding.btnOpenServerList.iconTint = ColorStateList.valueOf(0xFFF4F4F5.toInt())
        binding.btnOpenServerList.strokeWidth = oneDp
        binding.btnOpenServerList.strokeColor = ColorStateList.valueOf(0x4DFFFFFF)

        binding.btnSwitchServer.backgroundTintList = ColorStateList.valueOf(0xFF1A1A1D.toInt())
        binding.btnSwitchServer.setTextColor(0xFFF4F4F5.toInt())
        binding.btnSwitchServer.iconTint = ColorStateList.valueOf(0xFFF4F4F5.toInt())
        binding.btnSwitchServer.strokeWidth = oneDp
        binding.btnSwitchServer.strokeColor = ColorStateList.valueOf(0x66FFFFFF)
    }
}

private class NothingBackdropRenderer(context: Context) : ThemeBackdropRenderer {
    private val density = context.resources.displayMetrics.density
    private var state: ConnectVisualState = ConnectVisualState.DISCONNECTED
    private var time: Float = 0f

    private val bgPaint = Paint().apply {
        color = 0xFF050505.toInt()
        style = Paint.Style.FILL
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x16FFFFFF
        style = Paint.Style.FILL
    }
    private val scanPaint = Paint().apply {
        style = Paint.Style.FILL
    }

    override fun setState(state: ConnectVisualState) {
        this.state = state
    }

    override fun update(dtSec: Float) {
        time += dtSec
    }

    override fun draw(canvas: Canvas, width: Float, height: Float) {
        canvas.drawRect(0f, 0f, width, height, bgPaint)

        val step = 18f * density
        val radius = 0.85f * density
        var y = 10f * density
        while (y < height) {
            var x = 10f * density
            while (x < width) {
                canvas.drawCircle(x, y, radius, dotPaint)
                x += step
            }
            y += step
        }

        if (state == ConnectVisualState.CONNECTING) {
            val scanY = (time * 160f * density) % height
            val band = 22f * density
            scanPaint.shader = LinearGradient(
                0f, scanY - band, 0f, scanY + band,
                intArrayOf(0x00D71921, 0x26D71921, 0x00D71921),
                null,
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, scanY - band, width, scanY + band, scanPaint)
        }
    }
}

private class NothingHeroRenderer(context: Context) : ThemeHeroRenderer {
    override val replacesStandardButton: Boolean = true

    private val density = context.resources.displayMetrics.density
    private var state: ConnectVisualState = ConnectVisualState.DISCONNECTED
    private var label: String = ""
    private var isPressed: Boolean = false
    private var time: Float = 0f
    private var pressBounce: Float = 0f

    private val discPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF0E0E0E.toInt()
        style = Paint.Style.FILL
    }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x29FFFFFF
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
    }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
        textAlign = Paint.Align.CENTER
    }
    private val glyphRect = RectF()

    override fun setState(state: ConnectVisualState) {
        this.state = state
    }

    override fun setButtonLabel(label: String) {
        this.label = label
    }

    override fun onPressedChanged(pressed: Boolean) {
        isPressed = pressed
    }

    override fun update(dtSec: Float) {
        time += dtSec
        val targetPress = if (isPressed) 1f else 0f
        pressBounce += (targetPress - pressBounce) * (dtSec * 14f).coerceIn(0f, 1f)
    }

    override fun draw(canvas: Canvas, width: Float, height: Float) {
        val cx = width * 0.5f
        val cy = height * 0.5f
        val unit = min(width, height) / 240f
        val discRadius = 74f * unit
        val ringRadius = 96f * unit
        val pressScale = 1f - pressBounce * 0.04f

        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(pressScale, pressScale)

        // Core matte OLED disc
        canvas.drawCircle(0f, 0f, discRadius, discPaint)
        canvas.drawCircle(0f, 0f, discRadius, rimPaint)

        // 24-segment Glyph LED ring
        val segments = 24
        val head = (time * 1.45f) % 1f
        val sweepStep = 360f / segments
        val sweepGap = 4f
        glyphPaint.strokeWidth = 6.2f * unit
        glyphRect.set(-ringRadius, -ringRadius, ringRadius, ringRadius)

        for (i in 0 until segments) {
            val startAngle = i * sweepStep - 90f
            var alpha = 0.16f + 0.08f * sin(time * 1.8f)
            var rgb = 0x00FFFFFF

            when (state) {
                ConnectVisualState.CONNECTING -> {
                    var d = abs(i.toFloat() / segments - head)
                    d = min(d, 1f - d)
                    if (d < 0.22f) {
                        alpha = 1f - d / 0.22f
                        rgb = if (d < 0.06f) 0x00D71921 else 0x00FFFFFF
                    } else {
                        alpha = 0.10f
                    }
                }
                ConnectVisualState.CONNECTED -> {
                    alpha = 0.94f
                }
                ConnectVisualState.ERROR -> {
                    alpha = 0.22f + 0.50f * (0.5f + 0.5f * sin(time * 4f))
                    rgb = 0x00D71921
                }
                ConnectVisualState.DISCONNECTED -> Unit
            }

            val alphaInt = (alpha * 255f).toInt().coerceIn(0, 255)
            glyphPaint.color = rgb or (alphaInt shl 24)
            canvas.drawArc(glyphRect, startAngle, sweepStep - sweepGap, false, glyphPaint)
        }

        // Signature red indicator dot
        val dotOn = state == ConnectVisualState.CONNECTED ||
            (state == ConnectVisualState.CONNECTING && sin(time * 10f) > 0f) ||
            (state == ConnectVisualState.ERROR && sin(time * 5f) > 0f)
        dotPaint.color = if (dotOn) 0xFFD71921.toInt() else 0xFF2C2C2E.toInt()
        canvas.drawCircle(0f, -34f * unit, 4.5f * unit, dotPaint)

        // Procedural 5x7 dot-matrix dial label (OFF / SCAN / ON / ERR)
        val matrixText = DotMatrixGlyphs.labelForState(state)
        val dotR = (if (matrixText.length > 3) 2.1f else 3.0f) * unit
        val pitch = (if (matrixText.length > 3) 5.2f else 7.6f) * unit
        drawDotText(canvas, matrixText, 0f, 3f * unit, dotR, pitch)

        // Standard button label below the matrix dial (from R.string.*)
        if (label.isNotEmpty()) {
            labelPaint.color = when (state) {
                ConnectVisualState.CONNECTING, ConnectVisualState.ERROR -> 0xFFFCA5A5.toInt()
                else -> 0xFFA1A1AA.toInt()
            }
            labelPaint.textSize = (11.5f * unit).coerceAtLeast(11f * density)
            canvas.drawText(label, 0f, 44f * unit, labelPaint)
        }

        canvas.restore()
    }

    private fun drawDotText(
        canvas: Canvas,
        text: String,
        cx: Float,
        cy: Float,
        dotRadius: Float,
        pitch: Float
    ) {
        val glyphW = DotMatrixGlyphs.GLYPH_WIDTH
        val glyphH = DotMatrixGlyphs.GLYPH_HEIGHT
        val charGap = 1
        val totalCols = text.length * glyphW + (text.length - 1) * charGap
        val startX = cx - (totalCols - 1) * pitch * 0.5f
        val startY = cy - (glyphH - 1) * pitch * 0.5f

        var colOffset = 0
        for (ch in text) {
            val bitmap = DotMatrixGlyphs.glyphFor(ch)
            if (bitmap != null) {
                for (row in 0 until glyphH) {
                    val line = bitmap[row]
                    for (col in 0 until glyphW) {
                        val isOn = line[col] == '1'
                        dotPaint.color = if (isOn) Color.WHITE else 0x14FFFFFF
                        canvas.drawCircle(
                            startX + (colOffset + col) * pitch,
                            startY + row * pitch,
                            dotRadius,
                            dotPaint
                        )
                    }
                }
            }
            colOffset += glyphW + charGap
        }
    }
}
