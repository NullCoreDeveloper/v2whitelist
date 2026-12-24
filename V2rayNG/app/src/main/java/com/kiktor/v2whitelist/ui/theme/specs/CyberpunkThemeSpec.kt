package com.kiktor.v2whitelist.ui.theme.specs

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import com.kiktor.v2whitelist.R
import com.kiktor.v2whitelist.core.model.theme.AppVisualTheme
import com.kiktor.v2whitelist.core.model.theme.ConnectVisualState
import com.kiktor.v2whitelist.core.model.theme.NetrunnerMatrixSimulation
import com.kiktor.v2whitelist.core.model.theme.NetrunnerRainField
import com.kiktor.v2whitelist.databinding.ActivityMainBinding
import com.kiktor.v2whitelist.ui.theme.AppThemeSpec
import com.kiktor.v2whitelist.ui.theme.ThemeBackdropRenderer
import com.kiktor.v2whitelist.ui.theme.ThemeHeroRenderer
import kotlin.math.min

/**
 * Netrunner (Cyberpunk Breach Protocol) theme:
 * deep neon-black backdrop with cascading hex columns, chamfered 4x4 breach matrix,
 * subtle horizontal glitch during connecting, and calm cyan ICE-bypassed state.
 */
object CyberpunkThemeSpec : AppThemeSpec {
    override val theme: AppVisualTheme = AppVisualTheme.CYBERPUNK
    override val titleRes: Int = R.string.visual_theme_cyberpunk
    override val themeOverlayRes: Int = R.style.ThemeOverlay_App_Cyberpunk
    override val prefersDarkSystemBars: Boolean = true
    override val usesCustomHero: Boolean = true

    override fun createBackdropRenderer(context: Context): ThemeBackdropRenderer =
        CyberpunkBackdropRenderer(context)

    override fun createHeroRenderer(context: Context): ThemeHeroRenderer =
        CyberpunkHeroRenderer(context)

    override fun applyMainScreenStyle(
        context: Context,
        binding: ActivityMainBinding,
        state: ConnectVisualState
    ) {
        val density = context.resources.displayMetrics.density
        val oneDp = (1f * density).toInt().coerceAtLeast(1)

        binding.statusCard.setCardBackgroundColor(0xE612121F.toInt())
        binding.statusCard.strokeWidth = oneDp
        binding.statusCard.strokeColor = when (state) {
            ConnectVisualState.CONNECTED -> 0x9922B8C9.toInt()
            ConnectVisualState.CONNECTING, ConnectVisualState.ERROR -> 0x99D61945.toInt()
            ConnectVisualState.DISCONNECTED -> 0x66E5D220
        }

        binding.btnOpenServerList.backgroundTintList = ColorStateList.valueOf(0xFF1F1F36.toInt())
        binding.btnOpenServerList.iconTint = ColorStateList.valueOf(0xFFEBF4FF.toInt())
        binding.btnOpenServerList.strokeWidth = oneDp
        binding.btnOpenServerList.strokeColor = ColorStateList.valueOf(0x8022B8C9.toInt())

        binding.btnSwitchServer.backgroundTintList = ColorStateList.valueOf(0xFF0E3A44.toInt())
        binding.btnSwitchServer.setTextColor(0xFFB8F2FA.toInt())
        binding.btnSwitchServer.iconTint = ColorStateList.valueOf(0xFF22B8C9.toInt())
        binding.btnSwitchServer.strokeWidth = oneDp
        binding.btnSwitchServer.strokeColor = ColorStateList.valueOf(0x8022B8C9.toInt())
    }
}

private class CyberpunkBackdropRenderer(context: Context) : ThemeBackdropRenderer {
    private val density = context.resources.displayMetrics.density
    private val rain = NetrunnerRainField()
    private var state: ConnectVisualState = ConnectVisualState.DISCONNECTED

    private val bgPaint = Paint().apply {
        color = 0xFF0A0A12.toInt()
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
        textAlign = Paint.Align.CENTER
        textSize = 10f * density
    }

    override fun setState(state: ConnectVisualState) {
        this.state = state
    }

    override fun update(dtSec: Float) {
        rain.update(dtSec, state)
    }

    override fun draw(canvas: Canvas, width: Float, height: Float) {
        canvas.drawRect(0f, 0f, width, height, bgPaint)

        val rgb: Int
        val baseAlpha: Float
        when (state) {
            ConnectVisualState.CONNECTED -> {
                rgb = 0x0000F0FF
                baseAlpha = 0.20f
            }
            ConnectVisualState.CONNECTING, ConnectVisualState.ERROR -> {
                rgb = 0x00FF003C
                baseAlpha = 0.27f
            }
            ConnectVisualState.DISCONNECTED -> {
                rgb = 0x00FCEE0A
                baseAlpha = 0.12f
            }
        }

        val lineStep = 17f * density
        for (col in rain.columns) {
            val x = col.xNorm * width
            val count = col.tokens.size
            for (j in 0 until count) {
                val y = col.yNorm * height - j * lineStep
                if (y < -20f * density || y > height + 20f * density) continue
                val fade = (1f - j.toFloat() / count).coerceIn(0f, 1f)
                val alphaInt = (baseAlpha * fade * 255f).toInt().coerceIn(0, 255)
                if (alphaInt <= 2) continue
                textPaint.color = rgb or (alphaInt shl 24)
                canvas.drawText(col.tokens[j], x, y, textPaint)
            }
        }
    }
}

private class CyberpunkHeroRenderer(context: Context) : ThemeHeroRenderer {
    override val replacesStandardButton: Boolean = true

    private val density = context.resources.displayMetrics.density
    private val sim = NetrunnerMatrixSimulation()
    private var state: ConnectVisualState = ConnectVisualState.DISCONNECTED
    private var label: String = ""
    private var isPressed: Boolean = false
    private var pressBounce: Float = 0f

    private val boxPath = Path()
    private val cellRect = RectF()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(18f * density, 10f * density, 6f * density, 10f * density), 0f)
    }
    private val headerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textAlign = Paint.Align.LEFT
    }
    private val cellTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val hudPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
        textAlign = Paint.Align.CENTER
    }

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
        sim.update(dtSec, state)
        val targetPress = if (isPressed) 1f else 0f
        pressBounce += (targetPress - pressBounce) * (dtSec * 14f).coerceIn(0f, 1f)
    }

    override fun draw(canvas: Canvas, width: Float, height: Float) {
        val unit = min(width, height) / 260f
        val cx = width * 0.5f + sim.glitchOffsetUnits * unit
        val cy = height * 0.45f
        val pressScale = 1f - pressBounce * 0.04f

        val accent = when (state) {
            ConnectVisualState.CONNECTED -> 0xFF00F0FF.toInt()
            ConnectVisualState.CONNECTING, ConnectVisualState.ERROR -> 0xFFFF003C.toInt()
            ConnectVisualState.DISCONNECTED -> 0xFFFCEE0A.toInt()
        }
        val boxFill = when (state) {
            ConnectVisualState.CONNECTED -> 0xEB061820.toInt()
            ConnectVisualState.CONNECTING, ConnectVisualState.ERROR -> 0xEB1C080E.toInt()
            ConnectVisualState.DISCONNECTED -> 0xEB0E0E16.toInt()
        }

        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(pressScale, pressScale)

        // Outer rotating tech ring
        canvas.save()
        canvas.rotate(Math.toDegrees(sim.ringAngleRad.toDouble()).toFloat())
        ringPaint.color = (accent and 0x00FFFFFF) or (0x73 shl 24)
        ringPaint.strokeWidth = 2f * unit
        canvas.drawCircle(0f, 0f, 108f * unit, ringPaint)
        canvas.restore()

        // Chamfered 4x4 breach matrix box
        val half = 78f * unit
        val cut = 17f * unit
        boxPath.reset()
        boxPath.moveTo(-half + cut, -half)
        boxPath.lineTo(half, -half)
        boxPath.lineTo(half, half - cut)
        boxPath.lineTo(half - cut, half)
        boxPath.lineTo(-half, half)
        boxPath.lineTo(-half, -half + cut)
        boxPath.close()

        fillPaint.color = boxFill
        canvas.drawPath(boxPath, fillPaint)
        strokePaint.color = accent
        strokePaint.strokeWidth = 2.2f * unit
        canvas.drawPath(boxPath, strokePaint)

        // Header line inside box
        headerPaint.color = accent
        headerPaint.textSize = (8.8f * unit).coerceAtLeast(8.5f * density)
        canvas.drawText("BREACH_MATRIX // 4x4", -half + 16f * unit, -half + 14f * unit, headerPaint)

        // 4x4 hex byte grid
        val cell = 29f * unit
        val gx0 = -(cell * 2f) + cell * 0.5f
        val gy0 = -(cell * 2f) + cell * 0.5f + 8f * unit
        cellTextPaint.textSize = (11f * unit).coerceAtLeast(10f * density)
        val textFm = cellTextPaint.fontMetrics
        val textOffsetY = -(textFm.ascent + textFm.descent) * 0.5f

        for (r in 0 until NetrunnerMatrixSimulation.GRID_SIZE) {
            for (c in 0 until NetrunnerMatrixSimulation.GRID_SIZE) {
                val idx = r * NetrunnerMatrixSimulation.GRID_SIZE + c
                val x = gx0 + c * cell
                val y = gy0 + r * cell
                val isHot = sim.isCellHot(r, c, state)
                val isBypassed = state == ConnectVisualState.CONNECTED

                fillPaint.color = when {
                    isBypassed -> 0x2900F0FF
                    isHot -> 0x57FF003C
                    else -> 0x0AFFFFFF
                }
                cellRect.set(x - 11.5f * unit, y - 10.5f * unit, x + 11.5f * unit, y + 10.5f * unit)
                canvas.drawRect(cellRect, fillPaint)

                cellTextPaint.color = when {
                    isBypassed -> 0xFF00F0FF.toInt()
                    isHot -> Color.WHITE
                    state == ConnectVisualState.CONNECTING || state == ConnectVisualState.ERROR -> 0xB8FF4D79.toInt()
                    else -> 0xB8FCEE0A.toInt()
                }
                canvas.drawText(sim.gridTokens[idx], x, y + textOffsetY, cellTextPaint)
            }
        }

        // Decorative HUD line below the matrix frame
        hudPaint.color = accent
        hudPaint.textSize = (10.5f * unit).coerceAtLeast(10f * density)
        canvas.drawText(NetrunnerMatrixSimulation.hudLabelForState(state), 0f, half + 20f * unit, hudPaint)

        // Standard button label strictly below the HUD line
        if (label.isNotEmpty()) {
            labelPaint.color = when (state) {
                ConnectVisualState.CONNECTED -> 0xFFB8F2FA.toInt()
                ConnectVisualState.CONNECTING, ConnectVisualState.ERROR -> 0xFFFCA5A5.toInt()
                else -> 0xFFEBF4FF.toInt()
            }
            labelPaint.textSize = (12f * unit).coerceAtLeast(11.5f * density)
            canvas.drawText(label, 0f, half + 38f * unit, labelPaint)
        }

        canvas.restore()
    }
}
