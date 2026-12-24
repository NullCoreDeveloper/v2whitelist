package com.kiktor.v2whitelist.ui.theme.specs

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import com.kiktor.v2whitelist.R
import com.kiktor.v2whitelist.core.model.theme.AppVisualTheme
import com.kiktor.v2whitelist.core.model.theme.ConnectVisualState
import com.kiktor.v2whitelist.core.model.theme.StalkerDetectorSimulation
import com.kiktor.v2whitelist.databinding.ActivityMainBinding
import com.kiktor.v2whitelist.ui.theme.AppThemeSpec
import com.kiktor.v2whitelist.ui.theme.ThemeBackdropRenderer
import com.kiktor.v2whitelist.ui.theme.ThemeHeroRenderer
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Zone / PDA (Stalker-inspired) visual theme:
 * dark olive topographic PDA backdrop, procedural "Veles"-style detector with
 * two status LEDs, radar sweep, anomaly blips, artifact lock-on diamond, and
 * localized detector plate (deliberately hides the standard Start/Cancel/Stop text).
 */
object StalkerThemeSpec : AppThemeSpec {
    override val theme: AppVisualTheme = AppVisualTheme.STALKER
    override val titleRes: Int = R.string.visual_theme_stalker
    override val themeOverlayRes: Int = R.style.ThemeOverlay_App_Stalker
    override val prefersDarkSystemBars: Boolean = true
    override val usesCustomHero: Boolean = true

    override fun createBackdropRenderer(context: Context): ThemeBackdropRenderer =
        StalkerBackdropRenderer(context)

    override fun createHeroRenderer(context: Context): ThemeHeroRenderer =
        StalkerHeroRenderer(context)

    override fun applyMainScreenStyle(
        context: Context,
        binding: ActivityMainBinding,
        state: ConnectVisualState
    ) {
        val density = context.resources.displayMetrics.density
        val oneDp = (1f * density).toInt().coerceAtLeast(1)

        binding.statusCard.setCardBackgroundColor(0xE01E251C.toInt())
        binding.statusCard.strokeWidth = oneDp
        binding.statusCard.strokeColor = when (state) {
            ConnectVisualState.CONNECTED -> 0xB39BB848.toInt()
            ConnectVisualState.CONNECTING -> 0xB3D9A008.toInt()
            ConnectVisualState.ERROR -> 0xB3C83228.toInt()
            ConnectVisualState.DISCONNECTED -> 0x665C694C
        }

        binding.btnOpenServerList.backgroundTintList = ColorStateList.valueOf(0xFF293225.toInt())
        binding.btnOpenServerList.iconTint = ColorStateList.valueOf(0xFFE5ECD6.toInt())
        binding.btnOpenServerList.strokeWidth = oneDp
        binding.btnOpenServerList.strokeColor = ColorStateList.valueOf(0x669BB848)

        binding.btnSwitchServer.backgroundTintList = ColorStateList.valueOf(0xFF2F3E20.toInt())
        binding.btnSwitchServer.setTextColor(0xFFE2F3B2.toInt())
        binding.btnSwitchServer.iconTint = ColorStateList.valueOf(0xFF9BB848.toInt())
        binding.btnSwitchServer.strokeWidth = oneDp
        binding.btnSwitchServer.strokeColor = ColorStateList.valueOf(0x809BB848.toInt())
    }
}

private class StalkerBackdropRenderer(context: Context) : ThemeBackdropRenderer {
    private val density = context.resources.displayMetrics.density
    private val sim = StalkerDetectorSimulation(blipCount = 0)
    private var state: ConnectVisualState = ConnectVisualState.DISCONNECTED

    private val bgPaint = Paint().apply {
        color = 0xFF141914.toInt()
        style = Paint.Style.FILL
    }
    private val gridPaint = Paint().apply {
        color = 0x10A3C644
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val contourPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x0DA3C644
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
    }
    private val scanLinePaint = Paint().apply {
        color = 0x16D9A008
        style = Paint.Style.FILL
    }
    private val contourRect = RectF()

    override fun setState(state: ConnectVisualState) {
        this.state = state
    }

    override fun update(dtSec: Float) {
        sim.update(dtSec, state)
    }

    override fun draw(canvas: Canvas, width: Float, height: Float) {
        canvas.drawRect(0f, 0f, width, height, bgPaint)

        val step = 28f * density
        var x = 0f
        while (x <= width) {
            canvas.drawLine(x, 0f, x, height, gridPaint)
            x += step
        }
        var y = 0f
        while (y <= height) {
            canvas.drawLine(0f, y, width, y, gridPaint)
            y += step
        }

        // Subtle topographic isolines
        canvas.save()
        canvas.rotate(22f, width * 0.25f, height * 0.65f)
        contourRect.set(
            width * 0.25f - 115f * density,
            height * 0.65f - 64f * density,
            width * 0.25f + 115f * density,
            height * 0.65f + 64f * density
        )
        canvas.drawOval(contourRect, contourPaint)
        contourRect.inset(20f * density, 14f * density)
        canvas.drawOval(contourRect, contourPaint)
        canvas.restore()

        canvas.save()
        canvas.rotate(-19f, width * 0.78f, height * 0.32f)
        contourRect.set(
            width * 0.78f - 98f * density,
            height * 0.32f - 54f * density,
            width * 0.78f + 98f * density,
            height * 0.32f + 54f * density
        )
        canvas.drawOval(contourRect, contourPaint)
        canvas.restore()

        if (state == ConnectVisualState.CONNECTING) {
            val sy = sim.scanLineProgress(3.8f) * height
            canvas.drawRect(0f, sy, width, sy + 2.5f * density, scanLinePaint)
        }
    }
}

private class StalkerHeroRenderer(context: Context) : ThemeHeroRenderer {
    override val replacesStandardButton: Boolean = true

    private val sim = StalkerDetectorSimulation()
    private var state: ConnectVisualState = ConnectVisualState.DISCONNECTED
    private var isPressed: Boolean = false
    private var pressScale: Float = 1f

    private val readyLabel = context.getString(R.string.stalker_detector_ready)
    private val scanningLabel = context.getString(R.string.stalker_detector_scanning)
    private val lockedLabel = context.getString(R.string.stalker_detector_locked)
    private val errorLabel = context.getString(R.string.stalker_detector_error)

    private val bodyRect = RectF()
    private val gripRect = RectF()
    private val plateRect = RectF()
    private val sweepRect = RectF()
    private val clipPath = Path()
    private val diamondPath = Path()

    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val bodyStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF5C664C.toInt()
        style = Paint.Style.STROKE
    }
    private val gripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1D221A.toInt()
        style = Paint.Style.FILL
    }
    private val ledHousingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF10130E.toInt()
        style = Paint.Style.FILL
    }
    private val ledPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ledGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val screenBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF09140B.toInt()
        style = Paint.Style.FILL
    }
    private val screenBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF6A7C51.toInt()
        style = Paint.Style.STROKE
    }
    private val screenGridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x33A3C644
        style = Paint.Style.STROKE
    }
    private val sweepFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val sweepLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val blipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val diamondGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val diamondFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFD9F99D.toInt()
        style = Paint.Style.FILL
    }
    private val diamondStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF65A30D.toInt()
        style = Paint.Style.STROKE
    }
    private val plateFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val plateStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val plateTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }

    private var cachedBodyHeight = -1f

    override fun setState(state: ConnectVisualState) {
        this.state = state
    }

    override fun setButtonLabel(label: String) {
        // Deliberately hidden visually on the PDA detector theme; TalkBack uses ThemeHeroView.contentDescription.
    }

    override fun onPressedChanged(pressed: Boolean) {
        isPressed = pressed
    }

    override fun update(dtSec: Float) {
        sim.update(dtSec, state)
        val targetScale = if (isPressed) 0.96f else 1f
        pressScale += (targetScale - pressScale) * (dtSec * 14f).coerceIn(0f, 1f)
    }

    override fun draw(canvas: Canvas, width: Float, height: Float) {
        val base = min(width, height)
        val bw = base * 0.68f
        val bh = base * 0.80f
        val corner = base * 0.10f
        val cx = width / 2f
        val cy = height / 2f

        if (cachedBodyHeight != bh) {
            cachedBodyHeight = bh
            bodyPaint.shader = LinearGradient(
                -bw / 2f, -bh / 2f, bw / 2f, bh / 2f,
                intArrayOf(0xFF394034.toInt(), 0xFF262C22.toInt(), 0xFF191D16.toInt()),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
        }

        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(pressScale, pressScale)

        // Side grips
        val gripW = base * 0.032f
        val gripH = bh * 0.44f
        gripRect.set(-bw / 2f - gripW * 0.72f, -gripH / 2f, -bw / 2f + gripW * 0.28f, gripH / 2f)
        canvas.drawRoundRect(gripRect, gripW * 0.45f, gripW * 0.45f, gripPaint)
        gripRect.set(bw / 2f - gripW * 0.28f, -gripH / 2f, bw / 2f + gripW * 0.72f, gripH / 2f)
        canvas.drawRoundRect(gripRect, gripW * 0.45f, gripW * 0.45f, gripPaint)

        // Main detector casing
        bodyRect.set(-bw / 2f, -bh / 2f, bw / 2f, bh / 2f)
        canvas.drawRoundRect(bodyRect, corner, corner, bodyPaint)
        bodyStrokePaint.strokeWidth = base * 0.010f
        canvas.drawRoundRect(bodyRect, corner, corner, bodyStrokePaint)

        // Top two LEDs: Power (left) & Signal (right)
        val ledY = -bh / 2f + bh * 0.10f
        val ledSpacing = bw * 0.16f
        val ledOuterR = base * 0.028f
        val ledInnerR = base * 0.018f

        val powerColor = when (state) {
            ConnectVisualState.CONNECTED -> 0xFFA3C644.toInt()
            ConnectVisualState.ERROR -> 0xFFC83228.toInt()
            else -> 0xFF4B5540.toInt()
        }
        val powerGlow = when (state) {
            ConnectVisualState.CONNECTED -> 0.9f
            ConnectVisualState.ERROR -> 0.6f
            else -> 0.12f
        }
        drawLed(canvas, -ledSpacing, ledY, ledOuterR, ledInnerR, powerColor, powerGlow)

        val signalColor = when (state) {
            ConnectVisualState.CONNECTING -> 0xFFEAB308.toInt()
            ConnectVisualState.CONNECTED -> 0xFF4ADE80.toInt()
            ConnectVisualState.ERROR -> 0xFFEF4444.toInt()
            ConnectVisualState.DISCONNECTED -> 0xFF3E4538.toInt()
        }
        val signalGlow = when (state) {
            ConnectVisualState.CONNECTING -> sim.ledBlink
            ConnectVisualState.CONNECTED -> 0.95f
            ConnectVisualState.ERROR -> sim.ledBlink
            ConnectVisualState.DISCONNECTED -> 0f
        }
        drawLed(canvas, ledSpacing, ledY, ledOuterR, ledInnerR, signalColor, signalGlow)

        // Radar screen
        val sr = bw * 0.37f
        val sy = -bh * 0.05f
        canvas.drawCircle(0f, sy, sr, screenBgPaint)
        screenBorderPaint.strokeWidth = base * 0.012f
        canvas.drawCircle(0f, sy, sr, screenBorderPaint)

        canvas.save()
        clipPath.reset()
        clipPath.addCircle(0f, sy, sr - base * 0.008f, Path.Direction.CW)
        canvas.clipPath(clipPath)

        screenGridPaint.strokeWidth = base * 0.004f
        canvas.drawCircle(0f, sy, sr * 0.34f, screenGridPaint)
        canvas.drawCircle(0f, sy, sr * 0.67f, screenGridPaint)
        canvas.drawLine(-sr, sy, sr, sy, screenGridPaint)
        canvas.drawLine(0f, sy - sr, 0f, sy + sr, screenGridPaint)

        // Radar sweep beam
        if (state != ConnectVisualState.DISCONNECTED) {
            val sweepColor = when (state) {
                ConnectVisualState.CONNECTING -> 0x5CEAB308
                ConnectVisualState.ERROR -> 0x5CEF4444
                else -> 0x4CA3C644
            }
            val lineColor = when (state) {
                ConnectVisualState.CONNECTING -> 0xFFEAB308.toInt()
                ConnectVisualState.ERROR -> 0xFFEF4444.toInt()
                else -> 0xFFA3C644.toInt()
            }
            canvas.save()
            canvas.translate(0f, sy)
            canvas.rotate(Math.toDegrees(sim.radarAngleRad.toDouble()).toFloat())
            sweepFillPaint.shader = LinearGradient(
                0f, 0f, sr, 0f,
                intArrayOf(sweepColor, 0x00A3C644),
                null,
                Shader.TileMode.CLAMP
            )
            sweepRect.set(-sr, -sr, sr, sr)
            canvas.drawArc(sweepRect, -30f, 30f, true, sweepFillPaint)
            sweepLinePaint.color = lineColor
            sweepLinePaint.strokeWidth = base * 0.007f
            canvas.drawLine(0f, 0f, sr, 0f, sweepLinePaint)
            canvas.restore()
        }

        // Anomaly blips during CONNECTING
        if (sim.scan > 0.05f) {
            for (blip in sim.blips) {
                val intensity = sim.blipIntensity(blip)
                if (intensity <= 0f) continue
                val angle = blip.angleRad + sim.time * 0.25f
                val bx = cos(angle) * sr * blip.distanceFrac
                val by = sy + sin(angle) * sr * blip.distanceFrac
                val alpha = (intensity * 255f).toInt().coerceIn(0, 255)
                blipPaint.color = (alpha shl 24) or 0xEAB308
                canvas.drawCircle(bx, by, base * 0.015f, blipPaint)
            }
        }

        // Error warning cross pulse
        if (sim.errorGlow > 0.05f) {
            val alpha = (sim.errorGlow * (0.4f + 0.6f * sim.ledBlink) * 255f).toInt().coerceIn(0, 255)
            sweepLinePaint.color = (alpha shl 24) or 0xEF4444
            sweepLinePaint.strokeWidth = base * 0.014f
            val r = sr * 0.24f
            canvas.drawLine(-r, sy - r, r, sy + r, sweepLinePaint)
            canvas.drawLine(r, sy - r, -r, sy + r, sweepLinePaint)
        }

        // Locked artifact diamond in CONNECTED state
        if (sim.lock > 0.05f) {
            val ps = sim.artifactPulseScale() * sim.lock
            val dw = sr * 0.17f
            val dh = sr * 0.23f
            canvas.save()
            canvas.translate(0f, sy)
            canvas.scale(ps, ps)

            val glowAlpha = (sim.lock * 90f).toInt().coerceIn(0, 120)
            diamondGlowPaint.color = (glowAlpha shl 24) or 0xA3C644
            canvas.drawCircle(0f, 0f, dh * 1.45f, diamondGlowPaint)

            diamondPath.reset()
            diamondPath.moveTo(0f, -dh)
            diamondPath.lineTo(dw, 0f)
            diamondPath.lineTo(0f, dh)
            diamondPath.lineTo(-dw, 0f)
            diamondPath.close()
            canvas.drawPath(diamondPath, diamondFillPaint)
            diamondStrokePaint.strokeWidth = base * 0.006f
            canvas.drawPath(diamondPath, diamondStrokePaint)
            canvas.restore()
        }

        canvas.restore()

        // Bottom status plate inside detector body
        val plateW = bw * 0.78f
        val plateH = bh * 0.145f
        val plateCenterY = bh * 0.34f
        plateRect.set(-plateW / 2f, plateCenterY - plateH / 2f, plateW / 2f, plateCenterY + plateH / 2f)

        plateFillPaint.color = when (state) {
            ConnectVisualState.CONNECTED -> 0xFF3F5228.toInt()
            ConnectVisualState.ERROR -> 0xFF421916.toInt()
            else -> 0xFF2B3126.toInt()
        }
        plateStrokePaint.color = when (state) {
            ConnectVisualState.CONNECTED -> 0xFFA3C644.toInt()
            ConnectVisualState.CONNECTING -> 0xFFEAB308.toInt()
            ConnectVisualState.ERROR -> 0xFFEF4444.toInt()
            ConnectVisualState.DISCONNECTED -> 0xFF5C664C.toInt()
        }
        plateStrokePaint.strokeWidth = base * 0.007f
        canvas.drawRoundRect(plateRect, base * 0.032f, base * 0.032f, plateFillPaint)
        canvas.drawRoundRect(plateRect, base * 0.032f, base * 0.032f, plateStrokePaint)

        val plateText = when (state) {
            ConnectVisualState.CONNECTED -> lockedLabel
            ConnectVisualState.CONNECTING -> scanningLabel
            ConnectVisualState.ERROR -> errorLabel
            ConnectVisualState.DISCONNECTED -> readyLabel
        }
        plateTextPaint.color = when (state) {
            ConnectVisualState.CONNECTED -> 0xFFE4F9B3.toInt()
            ConnectVisualState.CONNECTING -> 0xFFFDE047.toInt()
            ConnectVisualState.ERROR -> 0xFFFECACA.toInt()
            ConnectVisualState.DISCONNECTED -> 0xFFE5ECD6.toInt()
        }

        val maxTextW = plateW * 0.88f
        var textSize = base * 0.044f
        plateTextPaint.textSize = textSize
        val measured = plateTextPaint.measureText(plateText)
        if (measured > maxTextW && measured > 0f) {
            textSize *= (maxTextW / measured)
            plateTextPaint.textSize = textSize
        }
        val textBaseline = plateCenterY - (plateTextPaint.descent() + plateTextPaint.ascent()) / 2f
        canvas.drawText(plateText, 0f, textBaseline, plateTextPaint)

        canvas.restore()
    }

    private fun drawLed(
        canvas: Canvas,
        x: Float,
        y: Float,
        outerR: Float,
        innerR: Float,
        color: Int,
        glow: Float
    ) {
        canvas.drawCircle(x, y, outerR, ledHousingPaint)
        if (glow > 0.05f) {
            val alpha = (glow * 115f).toInt().coerceIn(0, 140)
            ledGlowPaint.color = (alpha shl 24) or (color and 0x00FFFFFF)
            canvas.drawCircle(x, y, outerR * 1.65f, ledGlowPaint)
        }
        ledPaint.color = color
        canvas.drawCircle(x, y, innerR, ledPaint)
    }
}
